package top.shijiayue.mydb.backend.dm.logger;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import com.google.common.primitives.Bytes;

import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.backend.utils.Parser;
import top.shijiayue.mydb.common.Error;

/**
 * 日志文件读写
 * 
 * 日志文件标准格式为：
 * [XChecksum] [Log1] [Log2] ... [LogN] [BadTail]
 * 🔹 XChecksum：
 * 文件最开始的4字节，存的是一个全文件校验和。
 * 它是根据后面所有的日志数据（Log1~LogN）算出来的校验值。
 *🔹 Log1~LogN：
 * 多条合法的日志，每条记录一次数据库操作。
 *
 * XChecksum 为后续所有日志计算的Checksum，int类型
 * 🔹 BadTail：
 * 如果数据库崩溃，比如停电或异常关机，可能最后一次写日志只写了一部分 → 留下“尾巴”。
 * 这个尾巴就是 BadTail，恢复时可以根据校验和判断它不完整，然后丢弃。
 *
 * 每条正确日志的格式为：
 * [Size] [Checksum] [Data]
 * Size 4字节int 标识Data长度
 * 🔹 Size（4字节整数）：
 * 表示 Data 数据区的长度（字节数）。
 * 🔹 Checksum（4字节整数）：
 * 对 Data 这段内容计算出的校验值，用于验证这一条日志是否在写入过程中损坏。4字节int
 * 🔹 Data（长度=Size）：
 * 你要记录的实际日志数据
 *
 * 整体校验值是保证顺序和整体内容一致性
 * 单个日志内容校验是保证内容是否完好
 */
public class LoggerImpl implements Logger {

    private static final int SEED = 13331;

    private static final int OF_SIZE = 0;
    private static final int OF_CHECKSUM = OF_SIZE + 4;
    private static final int OF_DATA = OF_CHECKSUM + 4;
    
    public static final String LOG_SUFFIX = ".log";

    private RandomAccessFile file;
    private FileChannel fc;
    private Lock lock;

    private long position;  // 当前日志指针的位置
    private long fileSize;  // 初始化时记录，log操作不更新
    private int xChecksum;

    LoggerImpl(RandomAccessFile raf, FileChannel fc) {
        this.file = raf;
        this.fc = fc;
        lock = new ReentrantLock();
    }

    LoggerImpl(RandomAccessFile raf, FileChannel fc, int xChecksum) {
        this.file = raf;
        this.fc = fc;
        this.xChecksum = xChecksum;
        lock = new ReentrantLock();
    }

    void init() {
        //获取日志文件大小
        //获取头部xchecksum的数值大小
//✅ 读取文件整体校验和
//✅ 校验日志文件的一致性
//✅ 修剪可能存在的 BadTail
        long size = 0;
        try {
            size = file.length();
        } catch (IOException e) {
            Panic.panic(e);
        }
        if(size < 4) {
            Panic.panic(Error.BadLogFileException);
        }

        ByteBuffer raw = ByteBuffer.allocate(4);//准备一个4字节缓冲区，用来读取文件头的XChecksum。
        try {
            fc.position(0);
            fc.read(raw);
        } catch (IOException e) {
            Panic.panic(e);
        }
        int xChecksum = Parser.parseInt(raw.array());// 将4字节转换成int整数 → 得到文件中保存的XChecksum。
        this.fileSize = size;
        this.xChecksum = xChecksum; //将文件大小和读取到的XChecksum分别保存到LoggerImpl实例的成员变量里。

        checkAndRemoveTail();
    }

    //在数据库重启时检查日志文件的完整性，并移除BadTail（不完整的日志尾部）。
    // 检查并移除bad tail
    private void checkAndRemoveTail() {
        rewind();//position=4

        int xCheck = 0;//用0初始化一个新的xCheck变量，用来重新累积所有合法日志的整体校验值。
        while(true) {
            byte[] log = internNext();
            //因为日志是顺序写入的，如果中间一条日志损坏：
            //后面所有日志都不可信（可能是 BadTail、写了一半、顺序错乱等）；
            //如果继续读后面的日志 → 不仅无法保证一致性，还可能造成错误恢复。
            //所以只要发现一条日志读不到/损坏 → 截断文件到当前位置 → 丢弃后续所有内容。
            if(log == null) break;
            xCheck = calChecksum(xCheck, log);
        }
        if(xCheck != xChecksum) {
            Panic.panic(Error.BadLogFileException);
        }
      //如果while跑通 说明xchecksum一致
        try {
            truncate(position);//作用是 把文件截断到最后一条有效日志的末尾；position的每次更新都保证了是最完整的日志。
            //通过 FileChannel 做了 truncate，把文件内容截断到 position；
        } catch (Exception e) {
            Panic.panic(e);
        }
        //每当你通过 raf.read() 或 raf.write() 进行读/写时：
        //文件指针会根据读/写的数据长度自动向后移动。
        //比如从位置100读了10个字节 → 文件指针就会变到110。
        //当你用 FileChannel.truncate(x) 把文件截短后：
        //文件内容变短了，比如从 200字节 → 150字节；
        //但 RandomAccessFile 的文件指针不会自动变到新的文件尾，它依然停留在截断前的位置（比如200）。
        //如果此时继续 raf.read() 或 raf.write()，很可能从一个「无效位置」操作 → 报错或者产生不一致。
        try {
            file.seek(position);//将文件读写流的文件指针同步到当前位置（position）
        } catch (IOException e) {
            Panic.panic(e);
        }
        rewind();
    }

//    ✅ 校验有什么用？
//    你在写入日志的时候把 Data 和算好的 Checksum 一起写进文件。
//    下次数据库启动要恢复日志时：
//            1️⃣ 读这条日志的 Size=3。
//            2️⃣ 读到Data=0x01 0x02 0x03。
//            3️⃣ 用同样的算法重新算一次 checksum，结果应该是1026。
//            4️⃣ 比较文件里保存的 Checksum（1026）和算出来的是否相等。
//    一致 → 这条日志没损坏。
//    不一致 → 这条日志在磁盘上被破坏了
    //哈希校验
//    ✅ 什么是哈希校验？
//    哈希（Hash） 是把任意长度的数据通过某种算法映射成固定长度的值；
//    校验值（Checksum） 是用哈希算法对数据内容生成的，用于检测内容是否被篡改、损坏。
//            → 所以「哈希校验值」就是一种通过哈希计算得到的数字签名，用来验证数据完整性。
    private int calChecksum(int xCheck, byte[] log) {
        for (byte b : log) {
            xCheck = xCheck * SEED + b;//累积hash
        }
        return xCheck;
    }

    @Override
    public void log(byte[] data) {
        //把新的日志内容封装成 [Size][Checksum][Data] 格式；
        byte[] log = wrapLog(data);
        ByteBuffer buf = ByteBuffer.wrap(log);
        lock.lock();
        try {
            fc.position(fc.size());//它返回当前文件的大小（单位：字节）。等于「文件的当前总长度」。
            //文件通道的读/写位置设置到文件末尾：
            fc.write(buf);
        } catch(IOException e) {
            Panic.panic(e);
        } finally {
            lock.unlock();
        }
        updateXChecksum(log);
    }

    private void updateXChecksum(byte[] log) {
        this.xChecksum = calChecksum(this.xChecksum, log);//log的每个字节都去校验
        try {
            fc.position(0);
            fc.write(ByteBuffer.wrap(Parser.int2Byte(xChecksum)));
            fc.force(false);
        } catch(IOException e) {
            Panic.panic(e);
        }
    }

    private byte[] wrapLog(byte[] data) {
        byte[] checksum = Parser.int2Byte(calChecksum(0, data));//先计算出单个日志的校验和 再转换成数组
        byte[] size = Parser.int2Byte(data.length);//先计算出单个日志的长度 再转化成数组
        return Bytes.concat(size, checksum, data);//Bytes.concat(...) 可以把多个 byte 数组拼接成一个新的 byte 数组
    }

    @Override
    public void truncate(long x) throws Exception {
        lock.lock();
        try {
            fc.truncate(x);
        } finally {
            lock.unlock();
        }
    }

    // 逐条读取日志
    private byte[] internNext() {
        if(position + OF_DATA >= fileSize) {
            //🔹 判断是否还有足够的空间读取日志头部：
            //每条日志的最小长度是日志头 [Size(4)+Checksum(4)] → OF_DATA=8
            //如果当前位置+8已经超过文件大小 → 意味着剩下的空间不足读出一条完整的日志头 → 返回null，说明到文件末尾了。
            return null;
        }
        ByteBuffer tmp = ByteBuffer.allocate(4);//创建4字节缓冲区，用来读取日志的Size字段。
        try {
            fc.position(position);//将文件通道定位到当前 position，读取4字节到 tmp，表示日志Data的长度。
            fc.read(tmp);
        } catch(IOException e) {
            Panic.panic(e);
        }
        int size = Parser.parseInt(tmp.array());
        if(position + size + OF_DATA > fileSize) {
            return null;
            //如果当前位置 + 总长度 > 文件大小 → 表示这条日志在文件尾巴上被截断（BadTail），因为没有完整写完 → 返回null。
        }

        //现在可以确定这条日志是完整的
        //从当前位置读取整条日志内容到 buf。
        ByteBuffer buf = ByteBuffer.allocate(OF_DATA + size);
        try {
            fc.position(position);
            fc.read(buf);
        } catch(IOException e) {
            Panic.panic(e);
        }

        byte[] log = buf.array();//把读取到的完整日志内容放到 byte[] 里，方便后续处理。
        int checkSum1 = calChecksum(0, Arrays.copyOfRange(log, OF_DATA, log.length));//为什么是0？
        //因为这里要对单条日志的 Data 部分做「独立校验」，在这种场景下，校验是「从零开始计算」的！
        int checkSum2 = Parser.parseInt(Arrays.copyOfRange(log, OF_CHECKSUM, OF_DATA));
        if(checkSum1 != checkSum2) {
            return null;//如果不相等 → 日志内容在磁盘中被损坏或写入时没写完 → 返回null。
        }
        position += log.length;
        return log;//把 position 移到当前日志的末尾位置，准备下一次读取； 返回读取到的完整日志 [Size][Checksum][Data]。
    }

    @Override
    public byte[] next() {
        lock.lock();
        try {
            byte[] log = internNext();
            if(log == null) return null;
            return Arrays.copyOfRange(log, OF_DATA, log.length);//返回下一条日志的Data部分
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void rewind() {
        position = 4;
    }

    @Override
    public void close() {
        try {
            fc.close();
            file.close();
        } catch(IOException e) {
            Panic.panic(e);
        }
    }
    
}
