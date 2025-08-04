package top.guoziyang.mydb.backend.dm.logger;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.backend.utils.Parser;
import top.guoziyang.mydb.common.Error;

public interface Logger {
    void log(byte[] data); // 写入一条日志
    void truncate(long x) throws Exception;// 截断日志文件到指定长度（丢弃后面内容）
    byte[] next(); // 顺序读取下一条日志的data部分
    void rewind();// 重新从日志文件开头（XChecksum后）开始读取
    void close();

    //✅ 工厂方法：创建新日志文件
    public static Logger create(String path) {
        File f = new File(path+LoggerImpl.LOG_SUFFIX);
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
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "rw");
            fc = raf.getChannel();
        } catch (FileNotFoundException e) {
           Panic.panic(e);
        }

        ByteBuffer buf = ByteBuffer.wrap(Parser.int2Byte(0));// 初始XChecksum=0 先写一个4字节的初始整体校验和=0 → 表示文件从空开始。
        try {
            fc.position(0);
            fc.write(buf);
            fc.force(false);// 强制写入磁盘
            //metaData 这个布尔值控制是否同时刷新文件的元数据（比如文件创建时间、修改时间、大小变化等）：
            //false → 只保证文件内容刷新到磁盘，但不保证文件的元信息也同步刷新；
            //true → 同时保证文件内容 + 元数据刷新到磁盘。
        } catch (IOException e) {
            Panic.panic(e);
        }

        return new LoggerImpl(raf, fc, 0);
    }

    public static Logger open(String path) {
        //如果文件没有被损坏 那么管理的文件依然是原文件，所有日志都可用；
        //你可以通过 lg.next() 依次读取日志；
        //文件不会被截断。
        //如果文件被损坏了
        //日志文件会被安全地截短，移除坏尾巴。
        //截断后 LoggerImpl lg 依然返回给你；
        //但文件内容已经变成「只包含有效日志的干净文件」。
        File f = new File(path+LoggerImpl.LOG_SUFFIX);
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

        LoggerImpl lg = new LoggerImpl(raf, fc);//只是创建了一个 Java 对象实例，并不会在磁盘上新建任何文件。
        lg.init();// 调用init()做恢复：读取XChecksum，并校验&移除BadTail

        return lg;
    }
}
