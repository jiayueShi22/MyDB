package top.shijiayue.mydb.backend.utils;

import java.security.SecureRandom;
import java.util.Random;

//生成指定长度的随机字节数组
public class RandomUtil {
    //静态方法，可以直接通过 RandomUtil.randomBytes(...) 调用
    public static byte[] randomBytes(int length) {
        Random r = new SecureRandom();
        byte[] buf = new byte[length];
        r.nextBytes(buf);
        return buf;
    }
}
