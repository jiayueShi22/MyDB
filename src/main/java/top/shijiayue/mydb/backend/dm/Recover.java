package top.guoziyang.mydb.backend.dm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import com.google.common.primitives.Bytes;

import top.guoziyang.mydb.backend.common.SubArray;
import top.guoziyang.mydb.backend.dm.dataItem.DataItem;
import top.guoziyang.mydb.backend.dm.logger.Logger;
import top.guoziyang.mydb.backend.dm.page.Page;
import top.guoziyang.mydb.backend.dm.page.PageX;
import top.guoziyang.mydb.backend.dm.pageCache.PageCache;
import top.guoziyang.mydb.backend.tm.TransactionManager;
import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.backend.utils.Parser;

public class Recover {

    private static final byte LOG_TYPE_INSERT = 0;// 插入类型日志
    private static final byte LOG_TYPE_UPDATE = 1;// 更新类型日志

    private static final int REDO = 0;//重做
    private static final int UNDO = 1;//回滚

    static class InsertLogInfo {
        long xid;
        int pgno;
        short offset;
        byte[] raw;
    }

    static class UpdateLogInfo {
        long xid;
        int pgno;
        short offset;
        byte[] oldRaw;
        byte[] newRaw;
    }

    public static void recover(TransactionManager tm, Logger lg, PageCache pc) {
        System.out.println("Recovering...");
       // 2️⃣ 遍历日志，找到所有日志中涉及的最大页号：
        lg.rewind(); // 重置日志读取指针
        int maxPgno = 0;
        while(true) {
            byte[] log = lg.next();// 获取下一条日志
            if(log == null) break; // 没有日志了，结束循环
            int pgno;
            if(isInsertLog(log)) { // 判断插入/更新日志
                InsertLogInfo li = parseInsertLog(log); //它的作用是从一条日志二进制内容里，拆出插入操作的各个字段（事务ID、页号、偏移、插入数据）。
                pgno = li.pgno;
            } else {
                UpdateLogInfo li = parseUpdateLog(log);
                pgno = li.pgno;
            }
            if(pgno > maxPgno) {
                maxPgno = pgno; // 记录最大页号
            }
        }
        if(maxPgno == 0) {
            maxPgno = 1;//3️⃣ 如果没有日志，将最大页号置为1（至少要有PageOne）：
        }
        pc.truncateByBgno(maxPgno);//4️⃣ 截断数据库文件到最大页号（防止有脏数据或损坏页）：
        System.out.println("Truncate to " + maxPgno + " pages.");

        redoTranscations(tm, lg, pc);//5️⃣ redo所有已完成事务：
        System.out.println("Redo Transactions Over.");

        undoTranscations(tm, lg, pc);//6️⃣ undo所有未提交事务：
        System.out.println("Undo Transactions Over.");

        System.out.println("Recovery Over.");
    }

    private static void redoTranscations(TransactionManager tm, Logger lg, PageCache pc) {
        lg.rewind();// 把日志从头开始
        while(true) {
            byte[] log = lg.next();// 读取下一条日志data
            if(log == null) break;
            if(isInsertLog(log)) {// 如果是插入日志
                InsertLogInfo li = parseInsertLog(log);
                long xid = li.xid;//看看这个插入日志的状态
                if(!tm.isActive(xid)) {//不是active就重做
                    doInsertLog(pc, log, REDO);
                }
            } else {// 如果是更新日志
                UpdateLogInfo xi = parseUpdateLog(log);
                long xid = xi.xid;
                if(!tm.isActive(xid)) {
                    doUpdateLog(pc, log, REDO);
                }
            }
        }
    }

    private static void undoTranscations(TransactionManager tm, Logger lg, PageCache pc) {
        //✅ 创建 logCache 保存活跃事务的日志
        //定义一个 Map：
        //key = xid（事务ID）
        //value = 该事务的所有日志列表
        //目的是把每个活跃事务的日志独立收集起来，便于后面按事务倒序回滚。
        Map<Long, List<byte[]>> logCache = new HashMap<>();
        //✅ 从头开始遍历所有日志
        lg.rewind();
        while(true) {
            byte[] log = lg.next();
            if(log == null) break;
            if(isInsertLog(log)) {//插入
                InsertLogInfo li = parseInsertLog(log);
                long xid = li.xid;
                if(tm.isActive(xid)) {
                    if(!logCache.containsKey(xid)) {// logCache里没有就先初始化
                        logCache.put(xid, new ArrayList<>());
                    }
                    logCache.get(xid).add(log);// 把该日志加入该事务的日志列表
                }
            } else {//更新
                UpdateLogInfo xi = parseUpdateLog(log);
                long xid = xi.xid;
                if(tm.isActive(xid)) {
                    if(!logCache.containsKey(xid)) {
                        logCache.put(xid, new ArrayList<>());
                    }
                    logCache.get(xid).add(log);
                }
            }
        }
//以上，遍历完所有日志后：
//logCache中就存好了每个活跃事务的「完整操作序列」。
        // 对所有active log进行倒序undo
        //✅ 什么是 Entry<K, V>？
        //它是 Java Map 接口里定义的一个内部接口，表示「一对 key-value」。
        //entry.getKey() → 获取当前 entry 的 key。
        //entry.getValue() → 获取当前 entry 的 value。
        for(Entry<Long, List<byte[]>> entry : logCache.entrySet()) {
            List<byte[]> logs = entry.getValue();//取出当前事务的日志列表。
            for (int i = logs.size()-1; i >= 0; i --) {//从该事务日志列表的最后一条开始向前遍历（倒序）。回滚要从最后一步开始，逐步撤销到最初状态。
                byte[] log = logs.get(i);
                if(isInsertLog(log)) {
                    doInsertLog(pc, log, UNDO);
                } else {
                    doUpdateLog(pc, log, UNDO);
                }
            }
            tm.abort(entry.getKey());//调用 TransactionManager.abort(xid) 标记当前事务为已中止。
        }
    }

    private static boolean isInsertLog(byte[] log) {
        return log[0] == LOG_TYPE_INSERT;
    }

    // [LogType] [XID] [UID] [OldRaw] [NewRaw]
    private static final int OF_TYPE = 0;
    private static final int OF_XID = OF_TYPE+1;
    private static final int OF_UPDATE_UID = OF_XID+8;
    private static final int OF_UPDATE_RAW = OF_UPDATE_UID+8;

    //写成日志形式
    public static byte[] updateLog(long xid, DataItem di) {
        byte[] logType = {LOG_TYPE_UPDATE};
        byte[] xidRaw = Parser.long2Byte(xid);
        byte[] uidRaw = Parser.long2Byte(di.getUid());
        byte[] oldRaw = di.getOldRaw();
        SubArray raw = di.getRaw(); //对应的二进制内容就是[valid][size][data] dataitem
        byte[] newRaw = Arrays.copyOfRange(raw.raw, raw.start, raw.end);
        return Bytes.concat(logType, xidRaw, uidRaw, oldRaw, newRaw);
    }

    //一条 update 日志（二进制数组）解析成易用的 Java 对象，方便后续 redo/undo 使用。
    private static UpdateLogInfo parseUpdateLog(byte[] log) {
        UpdateLogInfo li = new UpdateLogInfo(); // 创建一个空的 UpdateLogInfo 对象
        li.xid = Parser.parseLong(Arrays.copyOfRange(log, OF_XID, OF_UPDATE_UID));//从日志里 OF_XID~OF_UPDATE_UID （1-9字节）拿到8字节的 XID。
        long uid = Parser.parseLong(Arrays.copyOfRange(log, OF_UPDATE_UID, OF_UPDATE_RAW));//这个 UID 里包含页号和页内偏移。
        li.offset = (short)(uid & ((1L << 16) - 1));//从 UID 里拆解出页内偏移：
        uid >>>= 32;
        li.pgno = (int)(uid & ((1L << 32) - 1));//从 UID 里拆解出页号：
        int length = (log.length - OF_UPDATE_RAW) / 2;//解析oldRaw和newRaw长度：
        li.oldRaw = Arrays.copyOfRange(log, OF_UPDATE_RAW, OF_UPDATE_RAW+length);//解析oldRaw：
        li.newRaw = Arrays.copyOfRange(log, OF_UPDATE_RAW+length, OF_UPDATE_RAW+length*2);//解析newRaw：
        return li;
    }

    //做更新日志的回滚/重做
    private static void doUpdateLog(PageCache pc, byte[] log, int flag) {
        int pgno;
        short offset;
        byte[] raw;
        if(flag == REDO) {
            UpdateLogInfo xi = parseUpdateLog(log);
            pgno = xi.pgno;
            offset = xi.offset;
            raw = xi.newRaw;
        } else {
            UpdateLogInfo xi = parseUpdateLog(log);
            pgno = xi.pgno;
            offset = xi.offset;
            raw = xi.oldRaw;
        }
        Page pg = null;
        try {
            pg = pc.getPage(pgno);
        } catch (Exception e) {
            Panic.panic(e);
        }
        try {
            PageX.recoverUpdate(pg, raw, offset);
        } finally {
            pg.release();
        }
    }


    // [LogType] [XID] [Pgno] [Offset] [Raw]
    // [0:LogType(1字节)][1-8:XID(8字节)][9-12:Pgno][13-14:Offset][15~:Raw]
    private static final int OF_INSERT_PGNO = OF_XID+8;
    private static final int OF_INSERT_OFFSET = OF_INSERT_PGNO+4;
    private static final int OF_INSERT_RAW = OF_INSERT_OFFSET+2;

    // insertLog()：生成插入日志
    //为什么没有写进磁盘？ 这个实体类是负责生成日志
    public static byte[] insertLog(long xid, Page pg, byte[] raw) {
        byte[] logTypeRaw = {LOG_TYPE_INSERT}; // 1字节，标识这是插入日志
        byte[] xidRaw = Parser.long2Byte(xid); // 8字节，事务ID
        byte[] pgnoRaw = Parser.int2Byte(pg.getPageNumber()); // 4字节，页号
        byte[] offsetRaw = Parser.short2Byte(PageX.getFSO(pg)); // 2字节，插入位置的偏移
        return Bytes.concat(logTypeRaw, xidRaw, pgnoRaw, offsetRaw, raw);// 拼接成完整日志
    }
    //InsertLogInfo li = parseInsertLog(log);
    //插入日志的解析器，
    //它的作用是从一条日志二进制内容里，拆出插入操作的各个字段（事务ID、页号、偏移、插入数据）。
    private static InsertLogInfo parseInsertLog(byte[] log) {
        InsertLogInfo li = new InsertLogInfo();//创建一个空的 InsertLogInfo 对象，用来存放解析结果。
        li.xid = Parser.parseLong(Arrays.copyOfRange(log, OF_XID, OF_INSERT_PGNO)); //包前不包后
        li.pgno = Parser.parseInt(Arrays.copyOfRange(log, OF_INSERT_PGNO, OF_INSERT_OFFSET));
        li.offset = Parser.parseShort(Arrays.copyOfRange(log, OF_INSERT_OFFSET, OF_INSERT_RAW));
        li.raw = Arrays.copyOfRange(log, OF_INSERT_RAW, log.length);
        return li;
    }

    //✅ doInsertLog()：执行插入日志
    //log就是日志的data
    private static void doInsertLog(PageCache pc, byte[] log, int flag) {
        InsertLogInfo li = parseInsertLog(log);// 先解析日志，获取插入信息
        Page pg = null;
        try {
            pg = pc.getPage(li.pgno); // 读取插入位置所在的页内容
        } catch(Exception e) {
            Panic.panic(e);
        }
        try {
            if(flag == UNDO) {
                DataItem.setDataItemRawInvalid(li.raw); // 如果是undo，把raw标记成invalid（逻辑删除）
            }
            PageX.recoverInsert(pg, li.raw, li.offset);// 把raw插回pg的offset位置（redo或undo）
        } finally {
            pg.release();  // 释放页面资源
        }
    }
}
