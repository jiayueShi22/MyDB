package top.guoziyang.mydb.client;

import java.io.IOException;
import java.net.Socket;
import java.net.UnknownHostException;

import top.guoziyang.mydb.transport.Encoder;
import top.guoziyang.mydb.transport.Packager;
import top.guoziyang.mydb.transport.Transporter;

//客户端启动入口
public class Launcher {
    public static void main(String[] args) throws UnknownHostException, IOException {
        Socket socket = new Socket("127.0.0.1", 9999);//客户端用 socket 连接本地 9999 端口（也就是服务器）
        Encoder e = new Encoder();//创建一个编码器，用来打包/解包数据（加上 flag 标记）
        Transporter t = new Transporter(socket);//网络发送器，把字节通过 socket 发出去
        Packager packager = new Packager(t, e);//将编码器和传输器合并为一体，封装为“打包并发送”功能

        Client client = new Client(packager); // ⑤ 构建客户端对象
        Shell shell = new Shell(client);//提供一个命令行界面，等你手动输入 SQL
        shell.run();//开始运行命令行界面，一行一行等你输入 SQL
    }
}
