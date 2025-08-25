package top.shijiayue.mydb.backend.utils;

import java.nio.ByteBuffer;
import java.util.Arrays;

import com.google.common.primitives.Bytes;

public class Parser {

    public static byte[] short2Byte(short value) {
        return ByteBuffer.allocate(Short.SIZE / Byte.SIZE).putShort(value).array();
        //ByteBuffer.allocate(2) 创建一个容量为2字节的 ByteBuffer
        //putShort(value)往 ByteBuffer 中写入一个 short（2字节），会自动把这个短整数拆分成两个字节存入 ByteBuffer。
        //array()把 ByteBuffer 内部的字节数组返回出来。
    }

    public static short parseShort(byte[] buf) {
        ByteBuffer buffer = ByteBuffer.wrap(buf, 0, 2);
        return buffer.getShort();
    }

    public static byte[] int2Byte(int value) {
        return ByteBuffer.allocate(Integer.SIZE / Byte.SIZE).putInt(value).array();
    }

    public static int parseInt(byte[] buf) {
        //wrap作用：把一个已有的 byte[] 数组“包裹”成一个 ByteBuffer 对象，
        // 方便你用 ByteBuffer 的方法去读取、操作这些字节。
        ByteBuffer buffer = ByteBuffer.wrap(buf, 0, 4);
        return buffer.getInt();//这个方法会从 当前位置开始连续读取 4 个字节，把它们拼接在一起，
        // 组成一个 Java 的 int 类型的数字（32 位 = 4 字节 = 范围是 -21亿 到 +21亿）。
    }

    public static long parseLong(byte[] buf) {
        ByteBuffer buffer = ByteBuffer.wrap(buf, 0, 8);
        return buffer.getLong();
    }

    //把一个 long 类型的数字（8 字节）转换成对应的 byte[8] 数组，用于写入文件、网络传输等。
    //.putLong(value)把传入的 long 值，拆分成 8 个字节（按照大端序），放入 ByteBuffer 中。
    public static byte[] long2Byte(long value) {
        //allocate作用：创建一个指定大小的 ByteBuffer 对象，并返回这个对象。
        //putLong(value)作用：把传入的 long 值，拆分成 8 个字节（按照大端序），放入 ByteBuffer 中。
        //array()作用：返回 ByteBuffer 对象中的所有字节，并返回一个 byte[] 数组。
        return ByteBuffer.allocate(Long.SIZE / Byte.SIZE).putLong(value).array();
    }

    public static ParseStringRes parseString(byte[] raw) {
        int length = parseInt(Arrays.copyOf(raw, 4));
        String str = new String(Arrays.copyOfRange(raw, 4, 4+length));
        return new ParseStringRes(str, length+4);
    }

    public static byte[] string2Byte(String str) {
        byte[] l = int2Byte(str.length());
        return Bytes.concat(l, str.getBytes());
    }

    public static long str2Uid(String key) {
        long seed = 13331;
        long res = 0;
        for(byte b : key.getBytes()) {
            res = res * seed + (long)b;
        }
        return res;
    }

}
