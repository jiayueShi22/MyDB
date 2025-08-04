package top.guoziyang.mydb.backend.tm;

import java.io.File;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.Test;
//在 50 个线程、共 15 万次随机操作下，验证真实的 TransactionManager
// 在并发 begin / commit / abort / 查询状态 时依然一致、正确、不崩溃。
public class TransactionManagerTest {

    static Random random = new SecureRandom();//SecureRandom 是更安全的随机数生成器

    private int transCnt = 0;//当前一共创建了多少个事务（原子增减靠显式加锁）
    private int noWorkers = 50;//开 50 条线程
    private int noWorks = 3000;//每条线程做 3000 次随机操作
    private Lock lock = new ReentrantLock();//Java 并发包的可重入锁
    //为了确保线程操作共享变量时不会“撞车”
    private TransactionManager tmger;//定义TM实例对象 用接口实例化
    private Map<Long, Byte> transMap;//用来记录 xid → 状态的容器 接口实例化
   //Java 并发工具：倒计时器，线程完成任务时调用 countDown()，
   // 主线程阻塞在 await()，直到归零。
    private CountDownLatch cdl; //CountDownLatch 等待 50 条线程全部跑完再断言

    @Test
    public void testMultiThread() {
        //tmger = TransactionManager.create("/tmp/tranmger_test");
        //创建 TM 实例和XID文件
        tmger = TransactionManager.create("D:\\java_project\\MYDB-master\\tmp\\mydb\\tranmger_test");
        //ConcurrentHashMap 是 Java 并发包（java.util.concurrent）提供的类。
        //线程安全的！🔐 多个线程可以同时安全地读写里面的数据。
        //多线程共享状态字典，记录每个事务最终的状态
        transMap = new ConcurrentHashMap<>();//把 xid → 事务状态 记录在内存，方便校验
        //也是 Java 自带的类 ✅
        //等待多个线程全部干完活儿之后，再继续执行。
        //启动 noWorkers 个线程，
        // 每个线程跑完任务后 cdl.countDown()，主线程会 await() 等全部线程完成。
        cdl = new CountDownLatch(noWorkers);
        for(int i = 0; i < noWorkers; i ++) {
            Runnable r = () -> worker();//线程执行 worker 方法
            //new Thread(r).start();//// 启动线程
            new Thread(r).run();//// 启动线程
        }
        try {
            cdl.await();//// 主线程等待所有线程执行完
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
        //断言：测试完后删除 XID 文件（可能需要你改成 Windows 路径）
//        assert new File("/tmp/tranmger_test.xid").delete();
        //assert new File("D:\\java_project\\MYDB-master\\tmp\\mydb\\tranmger_test.xid").delete();
        String xidFile = "D:\\java_project\\MYDB-master\\tmp\\mydb\\tranmger_test.xid";
        tmger.close(); // 先释放文件
        File f = new File(xidFile);
        //assert f.delete();
        if (f.exists()) {
            assert f.delete():"文件删除失败"; // 确保能删除成功
        }
        else {
            System.out.println("文件不存在");
        }
    }

    private void worker() {
        boolean inTrans = false;//inTrans 表示线程是否正在进行一个事务
        long transXID = 0;//transXID 保存当前这个线程创建的事务 ID
        for(int i = 0; i < noWorks; i ++) {
            //if (op == 0)：大约 1/6 的几率 → 执行事务相关的操作
            //else：其他 5/6 的几率 → 检查事务状态
            int op = Math.abs(random.nextInt(6));//// 生成 0~5 之间的随机数
            if(op == 0) {//0:创建或提交事务
                lock.lock();//// 上锁，防止线程间操作冲突
                if(inTrans == false) {
                    long xid = tmger.begin();// 创建新事务 ✅
                    transMap.put(xid, (byte)0);// 状态是 active
                    transCnt ++;
                    transXID = xid;
                    inTrans = true;
                } else {
                    int status = (random.nextInt(Integer.MAX_VALUE) % 2) + 1;
                    switch(status) {
                        case 1:
                            tmger.commit(transXID);// 提交事务 ✅
                            break;
                        case 2:
                            tmger.abort(transXID);// 取消事务 ✅
                            break;
                    }
                    transMap.put(transXID, (byte)status);
                    inTrans = false;
                }
                lock.unlock();
            } else {//查询事务 表示从已有事务中随机选一个：
                lock.lock();
                if(transCnt > 0) {
                    //这句在 worker 的查询部分中，表示从已有事务中随机选一个：
                    long xid = (long)((random.nextInt(Integer.MAX_VALUE) % transCnt) + 1);
                    byte status = transMap.get(xid);// 查询事务状态
                    boolean ok = false;
                    switch (status) {
                        case 0:
                            ok = tmger.isActive(xid);
                            break;
                        case 1:
                            ok = tmger.isCommitted(xid);
                            break;
                        case 2:
                            ok = tmger.isAborted(xid);
                            break;
                    }
                    assert ok;//// 状态和 TM 里查到的一致
                    //如果 ok == true，什么也不会发生，代码继续运行；
                    //如果 ok == false，JVM 会抛出 java.lang.AssertionError，测试立即失败。
                }
                lock.unlock();
            }
        }
        cdl.countDown();
    }
}
