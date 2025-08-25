package top.shijiayue.mydb.backend.dm;

import top.shijiayue.mydb.backend.dm.dataItem.DataItem;
import top.shijiayue.mydb.backend.dm.logger.Logger;
import top.shijiayue.mydb.backend.dm.page.PageOne;
import top.shijiayue.mydb.backend.dm.pageCache.PageCache;
import top.shijiayue.mydb.backend.tm.TransactionManager;

// DataManager 接口是整个 MYDB 读写数据的「顶层入口」，是数据库对上提供的核心操作 API。
public interface DataManager {
    DataItem read(long uid) throws Exception;//功能：通过 UID 从数据库中读取并返回一条数据。
    long insert(long xid, byte[] data) throws Exception;//功能：将一条数据插入到数据库中。
    void close();

    //✅ 表示 PageCache 允许缓存的页的总大小（单位是字节）。
    public static DataManager create(String path, long mem, TransactionManager tm) {
        //DataManager 是面向「数据」的，而事务管理是面向「事务」的；
        //但数据库插入、更新等操作必须与事务绑定：
        //例如 insert(xid, data) → 需要用 xid 表示是哪一个事务在插入
        //作用：创建一个全新的数据库文件 → 返回可用的 DataManager。
        //DataManager 在执行日志记录、恢复、回滚等操作时需要调用 tm 的接口判断事务状态：
        //事务是否 active？
        //事务已提交？
        //事务需要回滚？
        PageCache pc = PageCache.create(path, mem); // 创建数据页缓存池
        Logger lg = Logger.create(path); // 创建日志文件
        DataManagerImpl dm = new DataManagerImpl(pc, lg, tm);// 实现类
        dm.initPageOne();// 初始化第一页
        return dm;
    }

    public static DataManager open(String path, long mem, TransactionManager tm) {

        PageCache pc = PageCache.open(path, mem); // 打开缓存池
        Logger lg = Logger.open(path);// 打开日志
        DataManagerImpl dm = new DataManagerImpl(pc, lg, tm);// 创建DataManagerImpl实例对象
        if(!dm.loadCheckPageOne()) {// 检查第一页校验
            Recover.recover(tm, lg, pc); // 如果不一致 → 执行恢复
        }
        dm.fillPageIndex();
        PageOne.setVcOpen(dm.pageOne);
        dm.pc.flushPage(dm.pageOne);

        return dm;
    }
}
