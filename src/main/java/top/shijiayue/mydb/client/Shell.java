package top.guoziyang.mydb.client;

import java.util.Scanner;

//负责读取用户输入的 SQL，传给 Client，显示结果。
// 命令行界面
public class Shell {
    private Client client;

    public Shell(Client client) {
        this.client = client;
    }

    public void run() {
        Scanner sc = new Scanner(System.in);
        try {
            while(true) {
                System.out.print(":> ");// 显示命令提示符
                String statStr = sc.nextLine();// 读取一行 SQL
                if("exit".equals(statStr) || "quit".equals(statStr)) {
                    break; // 输入 exit/quit 则退出
                }
                try {
                    byte[] res = client.execute(statStr.getBytes()); // 调用 client 执行 SQL
                    System.out.println(new String(res)); // 打印服务器返回的结果
                } catch(Exception e) {
                    System.out.println(e.getMessage()); // 打印异常信息
                }

            }
        } finally {
            sc.close();
            client.close();
        }
    }
}
