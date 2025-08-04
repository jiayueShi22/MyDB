package top.guoziyang.mydb.backend.common;
//为了模拟一个“数组的切片”，也就是 用一个类来表示某段数组的一部分，
// 从 start 到 end（不包含 end），而不是复制数组内容。
public class SubArray {
    public byte[] raw;
    public int start;
    public int end;

    public SubArray(byte[] raw, int start, int end) {
        this.raw = raw;
        this.start = start;
        this.end = end;
    }
}
