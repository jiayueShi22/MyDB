package top.guoziyang.mydb.backend.utils;

public class Panic {
    public static void panic(Exception err) {
        err.printStackTrace();//“把错误的详细原因打印出来”，方便排查问题。
        System.exit(1);//1 非正常退出
    }
}
