package top.guoziyang.mydb.backend.tm;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.common.Error;

//TransactionManager（事务管理器）会创建并保存一个磁盘文件，用来记录所有事务的编号（XID）和它们当前的状态（
//给这个事务分配一个编号--XID），并记录每个事务的状态（是否已经提交、是否已经回滚）。
//把它的状态记录在文件里，比如：
//        事务1：active（进行中）
//        事务2：committed（已提交）
//        事务3：aborted（已回滚）
//        这个文件就是 XID 文件，它的格式固定，所以叫“XID 格式的文件”。
public interface TransactionManager {
    long begin();
    void commit(long xid);
    void abort(long xid);
    boolean isActive(long xid);
    boolean isCommitted(long xid);
    boolean isAborted(long xid);
    void close();

    //在指定路径上创建一个全新的 事务状态文件（XID 文件），并做好读取写入准备，
    // 以便用来记录每个事务的状态（active、committed、aborted）。
    public static TransactionManagerImpl create(String path) {
        //拼出完整文件名
        //path = "D:/mydb/"
        //XID_SUFFIX = "xid.log"
        //→ f = "D:/mydb/xid.log"
        File f = new File(path+TransactionManagerImpl.XID_SUFFIX);
        try {
            if(!f.createNewFile()) {
                Panic.panic(Error.FileExistsException);
            }
        } catch (Exception e) {
            Panic.panic(e);
        }
        //验证文件是否可读可写
        if(!f.canRead() || !f.canWrite()) {
            Panic.panic(Error.FileCannotRWException);
        }

        //是新建的xid文件并且可读可写 打开文件的读写通道
        FileChannel fc = null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "rw");
            fc = raf.getChannel();
        } catch (FileNotFoundException e) {
           Panic.panic(e);
        }

        // 写空XID文件头
        ByteBuffer buf = ByteBuffer.wrap(new byte[TransactionManagerImpl.LEN_XID_HEADER_LENGTH]);
        try {
            fc.position(0);
            fc.write(buf);
        } catch (IOException e) {
            Panic.panic(e);
        }
        
        return new TransactionManagerImpl(raf, fc);
    }

    public static TransactionManagerImpl open(String path) {
        File f = new File(path+TransactionManagerImpl.XID_SUFFIX);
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

        return new TransactionManagerImpl(raf, fc);
    }
}
