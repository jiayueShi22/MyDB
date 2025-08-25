package top.shijiayue.mydb.backend.dm.pageCache;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.backend.common.AbstractCache;
import top.shijiayue.mydb.backend.dm.page.Page;
import top.shijiayue.mydb.backend.dm.page.PageImpl;
import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.common.Error;

public class PageCacheImpl extends AbstractCache<Page> implements PageCache {
    
    private static final int MEM_MIN_LIM = 10;
    public static final String DB_SUFFIX = ".db";

    private RandomAccessFile file;
    private FileChannel fc;
    private Lock fileLock;

    private AtomicInteger pageNumbers;//当前数据库文件中已经存在的页面总数。

    //maxResource：缓存池最多能缓存多少页。
    //✅ 初始化 PageCacheImpl 对象
    //✅ 加载文件大小 → 设置当前已有页数
    //✅ 准备缓存容量、锁等资源
    //✅ 为后续数据库页面读写提供文件访问能力
    //这个数字在数据库文件被打开时就会被计算，并在新建页面时自增。
    PageCacheImpl(RandomAccessFile file, FileChannel fileChannel, int maxResource) {
        //调用父类 AbstractCache 的构造函数：
        //AbstractCache 需要知道缓存最大容量，用来做缓存溢出的控制。
        super(maxResource);
        //如果最大可缓存页数小于 MEM_MIN_LIM（最小内存页数限制），直接报错退出；
        //避免因为缓存太小导致性能极差。
        if(maxResource < MEM_MIN_LIM) {
            Panic.panic(Error.MemTooSmallException);
        }
        long length = 0;
        try {
            length = file.length();
        } catch (IOException e) {
            Panic.panic(e);
        }
        this.file = file;
        this.fc = fileChannel;
        this.fileLock = new ReentrantLock();
        this.pageNumbers = new AtomicInteger((int)length / PAGE_SIZE);
    }

    //newPage() 要同时在缓存池逻辑里安排一页、并把内容真实写到磁盘。
    public int newPage(byte[] initData) {
        int pgno = pageNumbers.incrementAndGet();//调用 incrementAndGet() 会把页号+1，然后返回新的页号
        //这里为什么先传 null？因为在新建页面时，它还没加入 PageCache 的缓存池，所以先不指定 pc。
        Page pg = new PageImpl(pgno, initData, null);
        // flush() 方法会把页面内容写到 文件末尾，相当于往数据库文件里「真正创建了新的一页」。
        flush(pg);
        return pgno;
    }

    //获取页面内容
    public Page getPage(int pgno) throws Exception {
        return get((long)pgno);
    }

    /**
     * 根据pageNumber从数据库文件中读取页数据，并包裹成Page
     */
    @Override
    protected Page getForCache(long key) throws Exception {
        int pgno = (int)key;
        long offset = PageCacheImpl.pageOffset(pgno);

        //8kb=8192个字节
        ByteBuffer buf = ByteBuffer.allocate(PAGE_SIZE);
        fileLock.lock();
        try {
            fc.position(offset);
            fc.read(buf);
        } catch(IOException e) {
            Panic.panic(e);
        }
        fileLock.unlock();
        return new PageImpl(pgno, buf.array(), this);
        //this 就是当前 PageCacheImpl 实例。
    }

    //关闭缓存，写回所有资源,时调用
    @Override
    protected void releaseForCache(Page pg) {
        if(pg.isDirty()) {
            flush(pg);
            pg.setDirty(false);
        }
    }

    public void release(Page page) {
        //该页面引用次数-1
        release((long)page.getPageNumber());
    }

    public void flushPage(Page pg) {
        flush(pg);
    }

    private void flush(Page pg) {
        int pgno = pg.getPageNumber();
        long offset = pageOffset(pgno);//通过页号计算它在文件中的字节偏移量。
//表示磁盘文件中该页的起始位置。
        fileLock.lock();//给文件通道加锁。
        try {
            ByteBuffer buf = ByteBuffer.wrap(pg.getData());
            fc.position(offset);
            fc.write(buf);
            //实际执行的是将页面的 8KB 数据写到磁盘文件对应页的位置。
            fc.force(false);
            //false 表示只保证文件内容刷盘，不要求刷文件元数据（比如文件创建时间等）。
        } catch(IOException e) {
            Panic.panic(e);
        } finally {
            fileLock.unlock();
        }
    }

    public void truncateByBgno(int maxPgno) {
        long size = pageOffset(maxPgno + 1);//返回当前参数页的开始字节
        try {
            file.setLength(size);
            //file.setLength(size) 会把当前打开的文件调整到 size 字节的长度：
            //如果 size 大于文件当前大小 → 文件会被扩展，新的部分用 0 填充；
            //如果 size 小于当前大小 → 文件会被截断，超出的部分直接丢弃。
        } catch (IOException e) {
            Panic.panic(e);
        }
        pageNumbers.set(maxPgno);//将当前缓存池里维护的「最大页号」重置为 maxPgno。
    }

    @Override
    public void close() {
        super.close();//调用父辈的close
        try {
            fc.close();
            file.close();
        } catch (IOException e) {
            Panic.panic(e);
        }
    }

    public int getPageNumber() {
        return pageNumbers.intValue();
        //返回当前缓存池有多少页，跟pg的getPN不一样，那个是返回所属页面
    }

    private static long pageOffset(int pgno) {
        return (pgno-1) * PAGE_SIZE;
    }
    
}
