package top.guoziyang.mydb.backend.dm.page;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.guoziyang.mydb.backend.dm.pageCache.PageCache;
//PageImpl 对象 = 8 KB 数据 + 锁 + 脏标志 + 自己的 PageCache 归属。
//PageImpl存储在内存中 也就是缓存中
public class PageImpl implements Page {
    private int pageNumber;//pageNumber 是这个页面的页号，该页号从 1 开始
    private byte[] data;//这个页实际包含的字节数据。
    private boolean dirty;//标志着这个页面是否是脏页面，在缓存驱逐的时候，脏页面需要被写回磁盘。
    private Lock lock;

    //如果你有多个 PageCache，同一个页号可能存在于多个 PageCache。
    //比如：日志缓存里的第3页、表数据缓存里的第3页
    //所以页号并不能决定 Page 属于哪个 PageCache！
    private PageCache pc;//方便在拿到 Page 的引用时可以快速对这个页面的缓存进行释放操作。

    //三个参数，所属页号，数据，存在于哪个缓存池
    public PageImpl(int pageNumber, byte[] data, PageCache pc) {
        this.pageNumber = pageNumber;
        this.data = data;
        this.pc = pc;
        lock = new ReentrantLock();
    }

    public void lock() {
        lock.lock();
    }

    public void unlock() {
        lock.unlock();
    }

    public void release() {
        pc.release(this);
    }

    public void setDirty(boolean dirty) {
        this.dirty = dirty;
    }

    public boolean isDirty() {
        return dirty;
    }

    public int getPageNumber() {
        return pageNumber;
    }

    public byte[] getData() {
        return data;
    }

}
