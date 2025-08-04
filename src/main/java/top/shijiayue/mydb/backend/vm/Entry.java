package top.guoziyang.mydb.backend.vm;

import java.util.Arrays;

import com.google.common.primitives.Bytes;

import top.guoziyang.mydb.backend.common.SubArray;
import top.guoziyang.mydb.backend.dm.dataItem.DataItem;
import top.guoziyang.mydb.backend.utils.Parser;

/**
 * VM向上层抽象出entry
 * entry结构：
 * [XMIN] [XMAX] [data]
 */
public class Entry {

    private static final int OF_XMIN = 0;
    private static final int OF_XMAX = OF_XMIN+8;
    private static final int OF_DATA = OF_XMAX+8;

    private long uid;//记录的唯一标识符。
    private DataItem dataItem;
    private VersionManager vm;//当前记录所属的版本管理器，方便后续回调操作。

    public static Entry newEntry(VersionManager vm, DataItem dataItem, long uid) {
        if (dataItem == null) {
            return null;
        }
        Entry entry = new Entry();
        entry.uid = uid;
        entry.dataItem = dataItem;
        entry.vm = vm;
        return entry;
    }

    //从 VersionManagerImpl 中通过 uid 加载一条记录（读取对应的 DataItem），再包装成 Entry 对象。
    public static Entry loadEntry(VersionManager vm, long uid) throws Exception {
        DataItem di = ((VersionManagerImpl)vm).dm.read(uid);
        return newEntry(vm, di, uid);
    }

    //✅ 封装一条记录原始数据
    //创建一条新的 entry 的原始字节表示。
    //将 XMIN 设置为 xid，XMAX 初始化为全 0，后接实际数据。
    public static byte[] wrapEntryRaw(long xid, byte[] data) {
        byte[] xmin = Parser.long2Byte(xid);
        byte[] xmax = new byte[8];
        return Bytes.concat(xmin, xmax, data);
    }

    public void release() {
        ((VersionManagerImpl)vm).releaseEntry(this);
    }

    //释放底层的 DataItem 资源。
    public void remove() {
        dataItem.release();
    }

    // 以深拷贝的形式返回内容  读取记录中实际数据部分（data）
    public byte[] data() {
        dataItem.rLock();
        try {
            SubArray sa = dataItem.data();//返回「DataItem有效数据」部分（不包含头部的 valid、size），用于外部读取值。
            //创建一个新的 byte[] 数组用于保存拷贝结果。
            //它的长度是：数据总长度 - 头部长度（XMIN + XMAX），即只保留纯 data 部分的长度。
            //OF_DATA = 16，因为前面有两个 long 类型字段（各 8 字节）。
            byte[] data = new byte[sa.end - sa.start - OF_DATA];
            System.arraycopy(sa.raw, sa.start+OF_DATA, data, 0, data.length);
            return data;
        } finally {
            dataItem.rUnLock();
        }
    }

    //读取 XMIN，即创建这条记录的事务 ID。
    public long getXmin() {
        dataItem.rLock();
        try {
            SubArray sa = dataItem.data();
            return Parser.parseLong(Arrays.copyOfRange(sa.raw, sa.start+OF_XMIN, sa.start+OF_XMAX));
        } finally {
            dataItem.rUnLock();
        }
    }

    //读取 XMAX，即删除这条记录的事务 ID（若为0则表示未被删除）。
    public long getXmax() {
        dataItem.rLock();
        try {
            SubArray sa = dataItem.data();
            return Parser.parseLong(Arrays.copyOfRange(sa.raw, sa.start+OF_XMAX, sa.start+OF_DATA));
        } finally {
            dataItem.rUnLock();
        }
    }

    //标记某条记录被“删除”  即设置这条 entry 的 XMAX 字段
    //将某条记录的 XMAX 字段设置为指定事务 ID（xid），表示该记录是由这个事务删除的。
    public void setXmax(long xid) {
        dataItem.before();//通知底层：我要开始修改数据了！ 记录修改前的旧数据（用于生成 undo 日志）。
        try {
            SubArray sa = dataItem.data();
            System.arraycopy(Parser.long2Byte(xid), 0, sa.raw, sa.start+OF_XMAX, 8);
        } finally {
            dataItem.after(xid);// 为xid生成update日志
            //在数据修改完成后（after阶段），为该修改生成一条 update 日志，并写入日志系统。
        }
    }

    public long getUid() {
        return uid;
    }
}
