package top.shijiayue.mydb.backend.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import top.shijiayue.mydb.backend.tbm.TableManager;
import top.shijiayue.mydb.transport.Encoder;
import top.shijiayue.mydb.transport.Package;
import top.shijiayue.mydb.transport.Packager;
import top.shijiayue.mydb.transport.Transporter;

// MYDB 服务端的完整实现，包括服务器启动、监听连接、处理请求等
public class Server {
    private int port; // 监听的端口号
    TableManager tbm; // 数据库核心管理器，后续会传入执行器执行 SQL

    public Server(int port, TableManager tbm) {
        this.port = port;//port 是在创建 Server 对象时，通过构造函数传进来的。
        this.tbm = tbm;
    }

    //启动服务器
    public void start() {
        ServerSocket ss = null;//创建一个 ServerSocket 对象，监听指定端口；
        try {
            ss = new ServerSocket(port);
        } catch (IOException e) {
            e.printStackTrace();//如果端口被占用、创建失败，则输出错误返回。
            return;
        }
        System.out.println("Server listen to port: " + port);//启动成功，控制台提示监听的端口号。
        ThreadPoolExecutor tpe = new ThreadPoolExecutor(10, 20, 1L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(100), new ThreadPoolExecutor.CallerRunsPolicy());
        try {
            while(true) {
                Socket socket = ss.accept();// 接收一个客户端连接
                Runnable worker = new HandleSocket(socket, tbm);// 创建一个工作线程
                tpe.execute(worker);// 交给线程池处理
            }
        } catch(IOException e) {
            e.printStackTrace();
        } finally {
            try {
                ss.close();
            } catch (IOException ignored) {}
        }
    }
}

//为每个客户端连接创建一个工作线程，执行 SQL 请求并返回结果
//每个对象对应一个连接，在单独的线程中运行。
class HandleSocket implements Runnable {
    private Socket socket;
    private TableManager tbm;

    public HandleSocket(Socket socket, TableManager tbm) {
        this.socket = socket;
        this.tbm = tbm;
    }

    @Override
    public void run() {//每个客户端线程的具体执行流程。  只负责处理一个客户端的请求流。
        InetSocketAddress address = (InetSocketAddress)socket.getRemoteSocketAddress();
        System.out.println("Establish connection: " + address.getAddress().getHostAddress()+":"+address.getPort());
        //打印客户端连接信息 输出连接客户端的 IP 地址和端口。
        Packager packager = null;
        try {
            Transporter t = new Transporter(socket);
            Encoder e = new Encoder();
            packager = new Packager(t, e);
        } catch(IOException e) {
            e.printStackTrace();
            try {
                socket.close();
            } catch (IOException e1) {
                e1.printStackTrace();
            }
            return;
        }
        Executor exe = new Executor(tbm);
        while(true) {
            Package pkg = null;
            try {
                pkg = packager.receive();//// 等待客户端发来的 SQL 请求
                //一旦客户端连接成功，就不断监听它发来的 SQL 请求
                //每来一个 SQL 请求，就处理一次
            } catch(Exception e) {
                break;
            }
            byte[] sql = pkg.getData();// 拿出 客户端发来的 SQL 字节
            byte[] result = null;
            Exception e = null;
            try {
                result = exe.execute(sql);// 执行 SQL
            } catch (Exception e1) {
                e = e1;
                e.printStackTrace();
            }
            pkg = new Package(result, e); // 包装结果或错误
            try {
                packager.send(pkg); // 发回给客户端
            } catch (Exception e1) {
                e1.printStackTrace();
                break;
            }
        }
        exe.close();
        try {
            packager.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
    
}