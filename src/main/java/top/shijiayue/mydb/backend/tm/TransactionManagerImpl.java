package top.guoziyang.mydb.backend.tm;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.backend.utils.Parser;
import top.guoziyang.mydb.common.Error;

public class TransactionManagerImpl implements TransactionManager {

    // XID文件头长度
    static final int LEN_XID_HEADER_LENGTH = 8;
    // 每个事务的占用长度
    private static final int XID_FIELD_SIZE = 1;

    // 事务的三种状态
    private static final byte FIELD_TRAN_ACTIVE   = 0;
	private static final byte FIELD_TRAN_COMMITTED = 1;
	private static final byte FIELD_TRAN_ABORTED  = 2;

    // 超级事务，永远为commited状态
    public static final long SUPER_XID = 0;

    static final String XID_SUFFIX = ".xid";
    
    private RandomAccessFile file;//表示事务状态被保存在一个磁盘文件中，这里用 RandomAccessFile 表示这个文件对象，它支持任意位置读写（因为我们可能要跳到第 XID 的字节去更新状态）。
    private FileChannel fc;//FileChannel 是 NIO 提供的文件通道对象，用于高效地读取 / 写入文件。它可以配合 ByteBuffer 做块读写。
    private long xidCounter;//用来记录当前已经创建的事务数量（下一个事务的编号）。比如你已经有了 10 个事务了，那么下一个事务的 XID 应该是 11。
    private Lock counterLock;//互斥锁，用来保证多个线程同时创建事务时，xidCounter 是安全的（防止两个事务获得同样的编号）。这是并发编程中的一个保护措施。

    //    在 MyDB 中，事务管理器（TM）要用一个文件来记录每个事务的状态（active/committed/aborted），
//    这段代码的作用是：初始化这个事务管理器对象，并准备好后续记录事务的能力。
    //传入的文件和通道对象保存下来（作为这个事务管理器管理的“XID 文件”）
    //这是构造器
    TransactionManagerImpl(RandomAccessFile raf, FileChannel fc) {
        this.file = raf;
        this.fc = fc;
        counterLock = new ReentrantLock();//ReentrantLock 是 Java 并发库中提供的一个显式互斥锁，它的特点是：
        //只能一个线程获得它,其他线程必须等待，直到锁被释放
        checkXIDCounter(); //得到xidCounter
    }

    /**
     * 检查XID文件是否合法
     * 读取XID_FILE_HEADER中的xidcounter，根据它计算文件的理论长度，对比实际长度
     */
    private void checkXIDCounter() {
        //读取整个 XID 文件的实际大小（单位是字节）。
        //如果读不到，说明文件坏了，直接报错退出（panic）。
        long fileLen = 0;
        try {
            fileLen = file.length();
        } catch (IOException e1) {
            Panic.panic(Error.BadXIDFileException);//项目自定义的一个报错函数，用于遇到严重错误时立刻终止程序。
        }
        //判断文件是不是太小（连头部 8 字节都没有）？
        //如果是，说明这个 XID 文件压根不合法，抛出异常。
        if(fileLen < LEN_XID_HEADER_LENGTH) {
            Panic.panic(Error.BadXIDFileException);
        }

        //以上说明文件并没有被损坏并且头部长度=8，则开始判断实际大小与理论大小一不一致
        //若都合理，则计算出有多少事务并且占用了多少个字节了已经
        ByteBuffer buf = ByteBuffer.allocate(LEN_XID_HEADER_LENGTH);//// 创建一个 8 字节的缓冲区
        try {
            fc.position(0);//将文件指针移动到文件开头
            fc.read(buf);//读取数据内容放到内存里（而不是直接处理文件）。 从文件中读取真实的字节数据，写入到 buf 中。
        } catch (IOException e) {
            Panic.panic(e);
        }
        this.xidCounter = Parser.parseLong(buf.array());
        long end = getXidPosition(this.xidCounter + 1);
        if(end != fileLen) {
            Panic.panic(Error.BadXIDFileException);
        }
    }

    // 根据事务xid取得其在xid文件中对应的位置
    private long getXidPosition(long xid) {

        return LEN_XID_HEADER_LENGTH + (xid-1)*XID_FIELD_SIZE;
    }

    // 更新xid事务的状态为status
    private void updateXID(long xid, byte status) {
        long offset = getXidPosition(xid); //计算这个事务在文件中应该写在哪个“位置（字节偏移量）”。
        byte[] tmp = new byte[XID_FIELD_SIZE];
        tmp[0] = status; //创建一个临时的字节数组（长度 = 1 字节），并把 status 这个状态码写进去。
        ByteBuffer buf = ByteBuffer.wrap(tmp);//把上面的 byte[] 包装成一个 ByteBuffer，用于写入文件。
        try {
            //把文件写入位置移动到 offset
            //把刚才那 1 个字节（status）写入磁盘
            fc.position(offset);
            fc.write(buf);
        } catch (IOException e) {
            Panic.panic(e);
        }
        try {
            //强制把文件的写入操作立即刷入磁盘（物理磁盘），防止系统崩溃时数据丢失。
            //false 表示不强制刷元数据，只刷内容就行（更快）
            fc.force(false);
        } catch (IOException e) {
            Panic.panic(e);
        }
    }

    // 将XID加一，并更新XID Header
    //每创建一个新的事务，就把 xidCounter（事务计数器）加 1，
    // 并写入磁盘文件的最开头（第 0~7 字节），确保系统重启后还能记得当前事务编号。

    //先把 long 类型的事务编号（比如 8）转换成一个 8 字节的 byte[] 数组（这是计算机存储数据时的底层格式）；
    //然后使用 ByteBuffer.wrap() 把这个字节数组包装成 ByteBuffer，这是 Java NIO 中用于高效读写文件或通道的缓冲区对象；
    //最后通过 fc.write(buf) 把这个 ByteBuffer 中的字节写入文件（磁盘）中对应位置。
    private void incrXIDCounter() {
        xidCounter ++;
        ByteBuffer buf = ByteBuffer.wrap(Parser.long2Byte(xidCounter));
        try {
            fc.position(0);
            fc.write(buf);
        } catch (IOException e) {
            Panic.panic(e);
        }
        try {
            fc.force(false);
        } catch (IOException e) {
            Panic.panic(e);
        }
    }

    // 开始一个事务，并返回XID
    public long begin() {
        counterLock.lock();
        try {
            long xid = xidCounter + 1;
            updateXID(xid, FIELD_TRAN_ACTIVE);//把对应的XID事务状态改为active
            incrXIDCounter();
            return xid;
        } finally {
            counterLock.unlock();
        }
    }

    // 提交XID事务
    public void commit(long xid) {
        updateXID(xid, FIELD_TRAN_COMMITTED);
    }

    // 回滚XID事务
    public void abort(long xid) {
        updateXID(xid, FIELD_TRAN_ABORTED);
    }

    // 检测XID事务是否处于status状态
    private boolean checkXID(long xid, byte status) {
        long offset = getXidPosition(xid);
        ByteBuffer buf = ByteBuffer.wrap(new byte[XID_FIELD_SIZE]);
        try {
            fc.position(offset);//把文件写入位置移动到 offset
            fc.read(buf);//读这 1 个字节
        } catch (IOException e) {
            Panic.panic(e);
        }
        return buf.array()[0] == status;
    }

    public boolean isActive(long xid) {
        if(xid == SUPER_XID) return false;
        return checkXID(xid, FIELD_TRAN_ACTIVE);
    }

    public boolean isCommitted(long xid) {
        if(xid == SUPER_XID) return true;
        return checkXID(xid, FIELD_TRAN_COMMITTED);
    }

    public boolean isAborted(long xid) {
        if(xid == SUPER_XID) return false;
        return checkXID(xid, FIELD_TRAN_ABORTED);
    }

    public void close() {
        try {
            fc.close();
            file.close();
        } catch (IOException e) {
            Panic.panic(e);
        }
    }

}
