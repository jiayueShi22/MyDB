package top.shijiayue.mydb.backend.dm.pageCache;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;

import top.shijiayue.mydb.backend.dm.page.Page;
import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.common.Error;
//接口（中层：页缓存池）
public interface PageCache {
    
    public static final int PAGE_SIZE = 1 << 13;
    //新增数据后，返回页号
    int newPage(byte[] initData);
    //输入页号，返回页面数据
    Page getPage(int pgno) throws Exception;
    void close();
    void release(Page page);

    //如果事务失败或回滚了，这些新建页是不需要的，应该删掉。
    //比如：
    //文件本来有 10 页
    //事务执行中新建到 13
    //但事务最后回滚了
    //这时 maxPgno=10，13、12、11 都是“无效页”，需要删除
    void truncateByBgno(int maxPgno);
    int getPageNumber();//反映「数据库整体」当前有多少页。

    void flushPage(Page pg);

    //当你「第一次初始化数据库」时（比如执行 MyDB --create），
    // 需要有一个崭新的空数据库文件 → 此时调用 PageCache.create() 新建文件。
    public static PageCacheImpl create(String path, long memory) {
        File f = new File(path+PageCacheImpl.DB_SUFFIX);
        try {
            if(!f.createNewFile()) {
                Panic.panic(Error.FileExistsException);
            }
        } catch (Exception e) {
            Panic.panic(e);
        }
        if(!f.canRead() || !f.canWrite()) {
            Panic.panic(Error.FileCannotRWException);
        }

        FileChannel fc = null;
        RandomAccessFile raf = null;//随机访问指的是你可以直接跳到文件中任意位置进行读写。
        try {
            raf = new RandomAccessFile(f, "rw");
            fc = raf.getChannel();
        } catch (FileNotFoundException e) {
           Panic.panic(e);
        }
        return new PageCacheImpl(raf, fc, (int)memory/PAGE_SIZE);
    }

    public static PageCacheImpl open(String path, long memory) {
        File f = new File(path+PageCacheImpl.DB_SUFFIX);
        if(!f.exists()) {
            Panic.panic(Error.FileNotExistsException);
        }
        if(!f.canRead() || !f.canWrite()) {
            Panic.panic(Error.FileCannotRWException);
        }

        FileChannel fc = null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "rw");
            fc = raf.getChannel();
        } catch (FileNotFoundException e) {
           Panic.panic(e);
        }
        return new PageCacheImpl(raf, fc, (int)memory/PAGE_SIZE);
    }
}
