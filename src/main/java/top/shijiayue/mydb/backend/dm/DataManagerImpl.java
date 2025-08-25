package top.shijiayue.mydb.backend.dm;

import top.shijiayue.mydb.backend.common.AbstractCache;
import top.shijiayue.mydb.backend.dm.dataItem.DataItem;
import top.shijiayue.mydb.backend.dm.dataItem.DataItemImpl;
import top.shijiayue.mydb.backend.dm.logger.Logger;
import top.shijiayue.mydb.backend.dm.page.Page;
import top.shijiayue.mydb.backend.dm.page.PageOne;
import top.shijiayue.mydb.backend.dm.page.PageX;
import top.shijiayue.mydb.backend.dm.pageCache.PageCache;
import top.shijiayue.mydb.backend.dm.pageIndex.PageIndex;
import top.shijiayue.mydb.backend.dm.pageIndex.PageInfo;
import top.shijiayue.mydb.backend.tm.TransactionManager;
import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.backend.utils.Types;
import top.shijiayue.mydb.common.Error;

public class DataManagerImpl extends AbstractCache<DataItem> implements DataManager {
//这些组件共同支撑数据库的插入、查询、事务与崩溃恢复。
    TransactionManager tm;// 事务管理器，管理事务生命周期
    PageCache pc;
    Logger logger;
    PageIndex pIndex;
    Page pageOne;

    //构造器
    public DataManagerImpl(PageCache pc, Logger logger, TransactionManager tm) {
        //将 PageCache、Logger、事务管理器等关键组件注入 DataManagerImpl。
        //初始化 PageIndex（用于快速找可用空间的页）。
        super(0); // 调用AbstractCache的构造器，初始缓存大小0（DataItem走缓存）
        this.pc = pc;
        this.logger = logger;
        this.tm = tm;
        this.pIndex = new PageIndex();
    }
//读取数据
    @Override
    public DataItem read(long uid) throws Exception {
        DataItemImpl di = (DataItemImpl)super.get(uid); // 从缓存或磁盘加载 DataItem
        if(!di.isValid()) {
            di.release(); // 无效就释放资源
            return null;
        }
        return di; // 返回有效的 DataItem
    }
//插入数据  哪个事务插入什么数据
    @Override
    public long insert(long xid, byte[] data) throws Exception {
        //1.插入的格式数据封装成DataItem格式
        byte[] raw = DataItem.wrapDataItemRaw(data);// 将数据包装成DataItem格式
        if(raw.length > PageX.MAX_FREE_SPACE) {
            throw Error.DataTooLargeException;
        }
        //2.获取插入页
        //public PageInfo(int pgno, int freeSpace)
        PageInfo pi = null;
        for(int i = 0; i < 5; i ++) { // 最多尝试5次，找可用页
            pi = pIndex.select(raw.length);// 从PageIndex里选可用页
            if (pi != null) {
                break;
            } else {
                int newPgno = pc.newPage(PageX.initRaw()); // 没有就新建页
                pIndex.add(newPgno, PageX.MAX_FREE_SPACE);
            }
        }
        if(pi == null) {// 5次都找不到或创建失败，抛错
            throw Error.DatabaseBusyException;
        }
       //3.插入操作数据 生成日志
        Page pg = null;
        int freeSpace = 0;
        try {
            pg = pc.getPage(pi.pgno);
            byte[] log = Recover.insertLog(xid, pg, raw); // 生成插入日志
            logger.log(log); // 写插入日志

            short offset = PageX.insert(pg, raw);// 在页里插入DataItem

            pg.release();
            return Types.addressToUid(pi.pgno, offset);// 返回插入记录的唯一ID

        } finally {
            // 将取出的pg重新插入pIndex
            if(pg != null) {
                pIndex.add(pi.pgno, PageX.getFreeSpace(pg));// 更新PageIndex可用空间
            } else {
                pIndex.add(pi.pgno, freeSpace);
            }
        }
    }

    @Override
    public void close() {
        super.close(); // 关闭 DataItem 缓存
        logger.close();

        PageOne.setVcClose(pageOne);// 标记PageOne已安全关闭
        pageOne.release();// 释放PageOne
        pc.close();  // 关闭 PageCache（包括刷盘）
    }

    // 为xid生成update日志
    //在数据修改完成后（after阶段），为该修改生成一条 update 日志，并写入日志系统。
    public void logDataItem(long xid, DataItem di) {
        byte[] log = Recover.updateLog(xid, di);// 生成一条update日志
        logger.log(log); // 写入日志系统
    }

    public void releaseDataItem(DataItem di) {
        super.release(di.getUid());//缓存中该页对这个DataItem的引用 减少页缓存对这条记录的引用计数
    }

    //将 UID 转换为页号+页内偏移，从磁盘或缓存中加载该 DataItem。
//    当缓存里没有DataItem时：
//
//    根据 UID 提取页号和偏移
//
//            加载对应的页
//
//    在页里的 offset 处解析并还原成 DataItem 对象
//
//    返回给调用方（比如 read()）
    @Override
    protected DataItem getForCache(long uid) throws Exception {
        //✅ 第一步：解析 UID 的 offset
        short offset = (short)(uid & ((1L << 16) - 1));
        //✅ 第二步：解析 UID 的页号
        uid >>>= 32;
        int pgno = (int)(uid & ((1L << 32) - 1));
        //✅ 第三步：从缓存池加载页
        Page pg = pc.getPage(pgno);
        return DataItem.parseDataItem(pg, offset, this);
    }

    @Override
    protected void releaseForCache(DataItem di) {
        di.page().release();// 释放DataItem所占用页的引用
    }

    // 在创建文件时初始化PageOne
    void initPageOne() {
        int pgno = pc.newPage(PageOne.InitRaw()); // 新建第一页（PageOne）
        assert pgno == 1;
        try {
            pageOne = pc.getPage(pgno);
        } catch (Exception e) {
            Panic.panic(e);
        }
        pc.flushPage(pageOne);
    }

    // 在打开已有文件时时读入PageOne，并验证正确性
    boolean loadCheckPageOne() {
        try {
            pageOne = pc.getPage(1);
        } catch (Exception e) {
            Panic.panic(e);
        }
        return PageOne.checkVc(pageOne);
    }

    //DataManagerImpl 启动时重建 PageIndex 的实际代码
    // 初始化pageIndex
    //保证插入操作可以快速找到「还没插满」的页面；提高性能，避免每次插入都全库遍历。
    void fillPageIndex() {
        int pageNumber = pc.getPageNumber();// 1️⃣ 获取缓存池中总页数（含第一页）
        for(int i = 2; i <= pageNumber; i ++) {
            Page pg = null;
            try {
                pg = pc.getPage(i);  // 3️⃣ 通过缓存池获取第 i 页
            } catch (Exception e) {
                Panic.panic(e);
            }
            pIndex.add(pg.getPageNumber(), PageX.getFreeSpace(pg)); // 5️⃣ 将「页号+空闲空间」加入 PageIndex
            pg.release();
        }
    }
    
}
