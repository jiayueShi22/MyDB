package top.guoziyang.mydb.backend.common;

import java.security.SecureRandom;
import java.util.Random;
import java.util.concurrent.CountDownLatch;

import org.junit.Test;

import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.common.Error;
//对缓存（Cache）系统的并发压力测试代码，
// 专门用于验证你之前实现的 AbstractCache 缓存机制是否在高并发条件下仍然稳定可靠。
public class CacheTest {

    static Random random = new SecureRandom();

    private CountDownLatch cdl;
    private MockCache cache;

    //CacheTest：并发压力测试类
    @Test
    public void testCache() {
        cache = new MockCache();// 创建缓存实例
        cdl = new CountDownLatch(200);// 等待 200 个线程完成任务
        //用 CountDownLatch 等待所有线程完成，防止主线程提前退出。
        ///每个线程执行完工作后调用一次：cdl.countDown();，计数器 -1。
        //主线程执行：cdl.await();，会阻塞等待直到计数器变为 0，才会继续往下执行。
        for(int i = 0; i < 200; i ++) {
            Runnable r = () -> work();
            new Thread(r).run();
        }
        try {
            cdl.await();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    //每个线程做什么？
    private void work() {
        for(int i = 0; i < 1000; i++) {
            long uid = random.nextInt(); // 生成一个随机 key
            long h = 0;
            try {
                h = cache.get(uid);// 尝试从缓存获取资源
            } catch (Exception e) {
                if(e == Error.CacheFullException) continue;
                Panic.panic(e);
            }
            assert h == uid;// 断言获取的资源等于 key（模拟中就是返回自己） 只在出错时提醒，断言通过时什么都不说。
            cache.release(h);
        }
        cdl.countDown(); // 当前线程任务完成
    }
}
