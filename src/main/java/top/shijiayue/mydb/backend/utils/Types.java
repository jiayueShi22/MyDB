package top.shijiayue.mydb.backend.utils;

public class Types {
    public static long addressToUid(int pgno, short offset) {
        long u0 = (long)pgno;
        long u1 = (long)offset;
        return u0 << 32 | u1;
        //比如：
        //页号 pgno=5
        //偏移 offset=200
        //执行：
        //u0=5 → 左移32位：0x00000005_00000000
        //u1=200：0x00000000_000000C8
        //拼接：0x00000005_000000C8 → 得到唯一 UID。
    }
}
