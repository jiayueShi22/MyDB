package top.shijiayue.mydb.client;

import top.shijiayue.mydb.transport.Package;
import top.shijiayue.mydb.transport.Packager;

public class Client {
    private RoundTripper rt;

    public Client(Packager packager) {
        this.rt = new RoundTripper(packager);
    }

    //真正将你写的 SQL 封装后发送给服务器，然后等待并解析服务器响应。
    public byte[] execute(byte[] stat) throws Exception {
        Package pkg = new Package(stat, null);// ① 把 SQL 包装成 Package（数据+无错误）
        Package resPkg = rt.roundTrip(pkg);// ② 发给服务器 → 等待回应  会再次接收到一个pkg
        if(resPkg.getErr() != null) {
            throw resPkg.getErr(); // ③ 如果服务器返回错误，就抛出
        }
        return resPkg.getData(); // ④ 返回真正结果（字节）
    }

    public void close() {
        try {
            rt.close();
        } catch (Exception e) {
        }
    }

}
