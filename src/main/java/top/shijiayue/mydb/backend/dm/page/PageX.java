package top.shijiayue.mydb.backend.dm.page;

import java.util.Arrays;

import top.shijiayue.mydb.backend.dm.pageCache.PageCache;
import top.shijiayue.mydb.backend.utils.Parser;

/**
 * PageX管理普通页
 * 普通页结构
 * [FreeSpaceOffset] [Data]
 * FreeSpaceOffset: 2字节 空闲位置开始偏移  就是开头空两格
 * 一个普通页面以一个 2 字节无符号数起始，表示这一页的空闲位置的偏移。剩下的部分都是实际存储的数据。
 */
public class PageX {
    
    private static final short OF_FREE = 0;//FSO存放的位置在页面最开始（第0字节）
    private static final short OF_DATA = 2;//数据区从第2字节开始
    //最大可用空间，即一页去掉2字节FSO后剩下的空间大小（假设8KB页就是8192-2=8190字节可用）。
    public static final int MAX_FREE_SPACE = PageCache.PAGE_SIZE - OF_DATA;

    //FSO是当前“页面已用空间的末尾”，它储存在页的前两个字节，需要每次插入前读取，插入后更新。
    //一开始的时候，页面还没有数据，但是要空两格，所以初始化时设置FSO为2字节。
    public static byte[] initRaw() {
        byte[] raw = new byte[PageCache.PAGE_SIZE];
        setFSO(raw, OF_DATA);
        return raw;
    }

    private static void setFSO(byte[] raw, short ofData) {
        //System.arraycopy(源数组, 源数组起始索引, 目标数组, 目标数组起始索引, 要复制的长度)
        //Parser.short2Byte(ofData)
        //这是你自己项目里的一个工具方法，作用是把 short 类型（2字节整数）转成 byte[]。
        System.arraycopy(Parser.short2Byte(ofData), 0, raw, OF_FREE, OF_DATA);
    }

    // 获取pg的FSO
    public static short getFSO(Page pg) {
        return getFSO(pg.getData());
    }
    private static short getFSO(byte[] raw) {
        //从页面0~1字节读取2字节并解析成short（FSO）。
        return Parser.parseShort(Arrays.copyOfRange(raw, 0, 2));
    }

    // 将raw插入pg中，返回插入位置
    public static short insert(Page pg, byte[] raw) {
        pg.setDirty(true);
        short offset = getFSO(pg.getData());
        //pg.getData() 的前两个字节（0和1字节）并不是直接表示“总共用了多少字节”，
        // 而是表示“下一次可插入位置的偏移量”，也就是当前页面中空闲空间的起点。
        System.arraycopy(raw, 0, pg.getData(), offset, raw.length);
        setFSO(pg.getData(), (short)(offset + raw.length));
        return offset;
    }

    // 获取页面的空闲空间大小
    public static int getFreeSpace(Page pg) {
        return PageCache.PAGE_SIZE - (int)getFSO(pg.getData());
    }

    // 将raw插入pg中的offset位置，并将pg的offset设置为较大的offset
    //这个offset是原始的位置，即插入位置。
    //在崩溃恢复时，如果插入数据完成了，但FSO更新没完成，就会导致 rawFSO < offset+raw.length。
    //PageX.recoverInsert(pg, li.raw, li.offset);// 把raw插回pg的offset位置（redo或undo）
    public static void recoverInsert(Page pg, byte[] raw, short offset) {
        pg.setDirty(true);
        System.arraycopy(raw, 0, pg.getData(), offset, raw.length);
        //数据内容已经插入到页面里了（也就是 pg.getData() 中插入区已经写好），
        // 但是页首的FSO值还没更新，仍然是插入前的旧值。
        short rawFSO = getFSO(pg.getData());
        if(rawFSO < offset + raw.length) {
            //System.arraycopy(源数组, 源数组起始索引, 目标数组, 目标数组起始索引, 要复制的长度)
            setFSO(pg.getData(), (short)(offset+raw.length));
        }
    }


    //你的数据库执行了 UPDATE 语句：更新已存在记录的某些字段，但没有扩展这条记录的长度。
    // 恢复数据，将raw插入pg中的offset位置，不更新update
    public static void recoverUpdate(Page pg, byte[] raw, short offset) {
        pg.setDirty(true);
        System.arraycopy(raw, 0, pg.getData(), offset, raw.length);
    }
}
