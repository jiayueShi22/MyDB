package top.shijiayue.mydb.backend.dm.dataItem;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import top.shijiayue.mydb.backend.common.SubArray;
import top.shijiayue.mydb.backend.dm.DataManagerImpl;
import top.shijiayue.mydb.backend.dm.page.Page;

/**
 * dataItem 结构如下：
 * [ValidFlag] [DataSize] [Data]
 * ValidFlag 1字节，0为合法，1为非法
 * DataSize  2字节，标识Data的长度
 */
public class DataItemImpl implements DataItem {

    static final int OF_VALID = 0;//OF_VALID：第0字节，是 valid 标志位；
    static final int OF_SIZE = 1;//OF_SIZE：第1-2字节，是 size；
    static final int OF_DATA = 3;//OF_DATA：第3字节起，是 raw 数据。

    private SubArray raw;// 表示DataItem在页中的数据区间
    private byte[] oldRaw;
    private Lock rLock;
    private Lock wLock;
    private DataManagerImpl dm;// 数据管理器，用于日志、释放等
    private long uid;
    private Page pg;

    // return new DataItemImpl(new SubArray(raw, offset, offset+length), new byte[length], pg, uid, dm);
    public DataItemImpl(SubArray raw, byte[] oldRaw, Page pg, long uid, DataManagerImpl dm) {
        this.raw = raw;
        this.oldRaw = oldRaw;
        ReadWriteLock lock = new ReentrantReadWriteLock();
        rLock = lock.readLock();
        wLock = lock.writeLock();
        this.dm = dm;
        this.uid = uid;
        this.pg = pg;
    }

    public boolean isValid() {
        return raw.raw[raw.start+OF_VALID] == (byte)0;//raw只是subarray，所以这里返回的是raw.raw
        //判断 DataItem 当前是否有效：
        //当 valid 标志位（第0字节）为0时，表示数据有效；
        //如果是1，则表示该DataItem已被删除。
    }

//返回「DataItem有效数据」部分（不包含头部的 valid、size），用于外部读取值。
    @Override
    public SubArray data() {
        return new SubArray(raw.raw, raw.start+OF_DATA, raw.end);
    }

    //before() 是为了修改前做快照，用于生成 undo 日志。
    @Override
    public void before() {
        wLock.lock(); // 上写锁：保证接下来对数据的操作是线程安全的
        pg.setDirty(true);
        //raw 是一个 SubArray 对象
        //raw.raw 是它里面持有的 整个字节数组
        System.arraycopy(raw.raw, raw.start, oldRaw, 0, oldRaw.length);
        //System.arraycopy(源数组, 源数组起始索引, 目标数组, 目标数组起始索引, 要复制的长度)
    }

    @Override
    public void unBefore() {//将 oldRaw（修改前的原始数据）复制回 raw.raw（页中当前的字节数组）；
        System.arraycopy(oldRaw, 0, raw.raw, raw.start, oldRaw.length);
        wLock.unlock();
    }

    @Override
    public void after(long xid) {
        dm.logDataItem(xid, this);// 写日志(undo/redo)
        wLock.unlock();
    }

    @Override
    public void release() {
        dm.releaseDataItem(this);// 归还DataItem到DataManager缓存池
    }

    @Override
    public void lock() {
        wLock.lock();
    }

    @Override
    public void unlock() {
        wLock.unlock();
    }

    @Override
    public void rLock() {
        rLock.lock();
    }

    @Override
    public void rUnLock() {
        rLock.unlock();
    }

    @Override
    public Page page() {
        return pg;
    }

    @Override
    public long getUid() {
        return uid;
    }

    @Override
    public byte[] getOldRaw() {
        return oldRaw;
    }

    @Override
    public SubArray getRaw() {
        return raw;
    }
    
}
