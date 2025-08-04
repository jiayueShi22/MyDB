package top.guoziyang.mydb.client;

import top.guoziyang.mydb.transport.Package;
import top.guoziyang.mydb.transport.Packager;

public class RoundTripper {
    private Packager packager;

    public RoundTripper(Packager packager) {
        this.packager = packager;
    }

    //📌 作用就是：
    //发一个请求，收一个回应 —— 所以叫 “Round Trip”（来回一趟）
    public Package roundTrip(Package pkg) throws Exception {
        packager.send(pkg); // 把 Package 编码+发送出去
        return packager.receive(); // 等待服务器返回一个 Package 并解码
    }

    public void close() throws Exception {
        packager.close();
    }
}
