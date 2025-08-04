package top.guoziyang.mydb.backend.dm.dataItem;

import java.util.Arrays;

import com.google.common.primitives.Bytes;

import top.guoziyang.mydb.backend.common.SubArray;
import top.guoziyang.mydb.backend.dm.DataManagerImpl;
import top.guoziyang.mydb.backend.dm.page.Page;
import top.guoziyang.mydb.backend.utils.Parser;
import top.guoziyang.mydb.backend.utils.Types;

//代表了「页内的一条记录」的抽象，并且提供了访问、锁定、修改等操作的统一接口。
public interface DataItem {
    SubArray data();//返回数据内容（有效数据部分，不含元信息），用于外部获取该 DataItem 的数据值。
    
    void before();//记录修改前的旧数据（用于生成 undo 日志）。
    void unBefore();//撤销 before 操作，释放旧数据快照。
    void after(long xid);
    void release();

    void lock();
    void unlock();
    void rLock();// 读锁
    void rUnLock();// 释放读锁

    Page page();// 返回 DataItem 所在的页对象
    long getUid(); // 返回 DataItem 的唯一 ID（基于页号和 offset 计算）
    byte[] getOldRaw();// 返回修改前的原始数据（for undo）
    SubArray getRaw();// 返回当前 DataItem 在页里的原始数据片段

    //这段方法用于包装一条要插入的数据，最终得到的 DataItem 原始内容格式是：
    //[valid(1字节)][size(2字节)][raw(任意长度)]
    public static byte[] wrapDataItemRaw(byte[] raw) {
        byte[] valid = new byte[1]; // 1字节，用作有效性标志位
        byte[] size = Parser.short2Byte((short)raw.length);
        return Bytes.concat(valid, size, raw); // 拼接成 DataItem 格式：[valid][size][raw]
    }

    // 从页面的offset处解析处dataitem
    //数据页里的二进制内容「还原」成 Java 中的 DataItemImpl 实例的核心逻辑。
    //功能：从页 pg 的 offset 处，读取并构造一个 DataItem 实例。
    public static DataItem parseDataItem(Page pg, short offset, DataManagerImpl dm) {
        //拿到这个数据data的大小，dataitem整体的大小，计算uid，返回dataitemimpl的实例对象
        byte[] raw = pg.getData();//整个页的 byte[]
        //读取 DataItem 中 size 字段： raw中的 offset+OF_SIZE 到 offset+OF_DATA
        short size = Parser.parseShort(Arrays.copyOfRange(raw, offset+DataItemImpl.OF_SIZE, offset+DataItemImpl.OF_DATA));
        short length = (short)(size + DataItemImpl.OF_DATA);//计算完整的 DataItem 长度：
        long uid = Types.addressToUid(pg.getPageNumber(), offset);//计算并生成该 DataItem 的 UID（唯一标识符）：
        // 把当前页号和 offset 编码到一个 long 值中。
       //它会封装这条 DataItem 在页里的二进制数据（SubArray），以及管理它所需要的元数据（旧数据、所在页、UID、DataManagerImpl）。
        //DataManagerImpl dm 是 DataItem 和数据库管理的纽带，让 DataItem 能借助 dm 完成日志、事务、回滚等操作。
        return new DataItemImpl(new SubArray(raw, offset, offset+length), new byte[length], pg, uid, dm);
    }

    public static void setDataItemRawInvalid(byte[] raw) {
        raw[DataItemImpl.OF_VALID] = (byte)1;//把 DataItem 字节数组的第0个位置（valid标志位）写成 1 → 表示「这条数据无效（已被删除）」；
    }
}
