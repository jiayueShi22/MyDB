package top.shijiayue.mydb.backend.dm.page;

import java.util.Arrays;

import top.shijiayue.mydb.backend.dm.pageCache.PageCache;
import top.shijiayue.mydb.backend.utils.RandomUtil;

/**
 * 特殊管理第一页
 * ValidCheck
 * db启动时给100~107字节处填入一个随机字节，db关闭时将其拷贝到108~115字节
 * 用于判断上一次数据库是否正常关闭
 * 。具体的原理是，在每次数据库启动时，会生成一串随机字节，存储在 100 ~ 107 字节。
 * 在数据库正常关闭时，会将这串字节，拷贝到第一页的 108 ~ 115 字节。
 * 这样数据库在每次启动时，就会检查第一页两处的字节是否相同，以此来判断上一次是否正常关闭。
 * 数据库文件的第一页，通常用作一些特殊用途，比如存储一些元数据，用来启动检查什么的。
 * MYDB 的第一页，只是用来做启动检查。
 */
public class PageOne {
    private static final int OF_VC = 100;
    private static final int LEN_VC = 8;

    //用于初始化一页数据（比如数据库第一次创建文件时，第一页不存在，需要全新创建）。
    //生成一个8KB（8192字节）的空页面，并把随机值写到100~107字节。
    //返回这页的字节数组，
    public static byte[] InitRaw() {
        byte[] raw = new byte[PageCache.PAGE_SIZE];//生产8192个字节的数组 一页数据
        setVcOpen(raw);//调用 setVcOpen 给 100~107 字节写入一个随机值。
        return raw;
    }

    //下次打开数据库 → 加载第一页后 → setVcOpen(Page)
    //🔹 对外提供易用的接口
    //数据库的其他模块操作的是 Page 对象（封装了页面数据和元信息），所以调用者用 Page 参数就够了，比如：
    //PageOne.setVcOpen(page);
    //🔹 内部处理实际的字节数组
    //真正需要操作的内容是 Page 中的数据（byte[]），所以提供一个私有方法接收 byte[] 参数，专注于数据细节。
    public static void setVcOpen(Page pg) {
        pg.setDirty(true);
        setVcOpen(pg.getData());
    }


    //把一个 8 字节的随机数写到页面的 100~107 字节位置。
    private static void setVcOpen(byte[] raw) {
        System.arraycopy(RandomUtil.randomBytes(LEN_VC), 0, raw, OF_VC, LEN_VC);
    ///（要复制的数组，要复制的数组的起始位置，目标数组，目标数组要放置数据的起始位置，要复制的长度）
    }

    public static void setVcClose(Page pg) {
        pg.setDirty(true);
        setVcClose(pg.getData());
    }

    private static void setVcClose(byte[] raw) {
        System.arraycopy(raw, OF_VC, raw, OF_VC+LEN_VC, LEN_VC);
    }

    public static boolean checkVc(Page pg) {
        return checkVc(pg.getData());
    }

    private static boolean checkVc(byte[] raw) {
        //copyOfRange从数组中截取一段范围并返回新数组。
        return Arrays.equals(Arrays.copyOfRange(raw, OF_VC, OF_VC+LEN_VC), Arrays.copyOfRange(raw, OF_VC+LEN_VC, OF_VC+2*LEN_VC));
    }
}
