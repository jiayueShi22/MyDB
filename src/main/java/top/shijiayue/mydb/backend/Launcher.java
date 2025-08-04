package top.guoziyang.mydb.backend;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.CommandLineParser;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import top.guoziyang.mydb.backend.dm.DataManager;
import top.guoziyang.mydb.backend.server.Server;
import top.guoziyang.mydb.backend.tbm.TableManager;
import top.guoziyang.mydb.backend.tm.TransactionManager;
import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.backend.vm.VersionManager;
import top.guoziyang.mydb.backend.vm.VersionManagerImpl;
import top.guoziyang.mydb.common.Error;

//服务器的启动入口
//MYDB 的启动入口是 Launcher 类，它负责根据用户在命令行里输入的参数（比如 -create 或 -open）来决定：
//是 创建一个新的数据库文件
//还是 打开一个已有的数据库并启动服务器
public class Launcher {

    public static final int port = 9999;

    public static final long DEFALUT_MEM = (1<<20)*64;
    public static final long KB = 1 << 10;
	public static final long MB = 1 << 20;
	public static final long GB = 1 << 30;

    //定义命令行参数格式：
    public static void main(String[] args) throws ParseException {
        Options options = new Options();//创建一个 Options 对象，表示程序允许的命令行参数
        options.addOption("open", true, "-open DBPath");
        options.addOption("create", true, "-create DBPath");
        options.addOption("mem", true, "-mem 64MB");
        //解析命令行参数：
        CommandLineParser parser = new DefaultParser();
        CommandLine cmd = parser.parse(options,args);

        if(cmd.hasOption("open")) {
            openDB(cmd.getOptionValue("open"), parseMem(cmd.getOptionValue("mem")));
            return;
        }
        if(cmd.hasOption("create")) {
            createDB(cmd.getOptionValue("create"));
            return;
        }
        System.out.println("Usage: launcher (open|create) DBPath");
    }

    //这个函数不会启动服务器，只是初始化数据库结构。
    private static void createDB(String path) {
        //在指定路径上创建一个全新的 事务状态文件（XID 文件），并做好读取写入准备，
        // 以便用来记录每个事务的状态（active、committed、aborted）。
        TransactionManager tm = TransactionManager.create(path);
        //创建数据页文件 用来存储表中的数据项
        DataManager dm = DataManager.create(path, DEFALUT_MEM, tm);
        //创建版本控制器	管理并发、MVCC，可见性判断等
        VersionManager vm = new VersionManagerImpl(tm, dm);
        //初始化表结构文件	创建空表管理区
        TableManager.create(path, vm, dm);
        tm.close();
        dm.close();
    }

    //打开数据库并启动服务器（对外服务）
    private static void openDB(String path, long mem) {
        TransactionManager tm = TransactionManager.open(path);
        DataManager dm = DataManager.open(path, mem, tm);
        VersionManager vm = new VersionManagerImpl(tm, dm);
        TableManager tbm = TableManager.open(path, vm, dm);
        new Server(port, tbm).start(); // 🚀 启动服务器 启动服务监听端口，等待客户端连接
    }

    //辅助函数：解析内存参数
    //用户可以输入 -mem 64MB，你就能把它转换为字节数（比如 64*1024*1024）
    //默认是 DEFALUT_MEM（常量，通常是 64MB）
    private static long parseMem(String memStr) {
        if(memStr == null || "".equals(memStr)) {
            return DEFALUT_MEM;
        }
        if(memStr.length() < 2) {
            Panic.panic(Error.InvalidMemException);
        }
        String unit = memStr.substring(memStr.length()-2);
        long memNum = Long.parseLong(memStr.substring(0, memStr.length()-2));
        switch(unit) {
            case "KB":
                return memNum*KB;
            case "MB":
                return memNum*MB;
            case "GB":
                return memNum*GB;
            default:
                Panic.panic(Error.InvalidMemException);
        }
        return DEFALUT_MEM;
    }
}
