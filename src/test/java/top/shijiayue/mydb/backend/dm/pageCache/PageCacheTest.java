package top.guoziyang.mydb.backend.dm.pageCache;

import java.io.File;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.Test;

import top.guoziyang.mydb.backend.dm.page.Page;
import top.guoziyang.mydb.backend.utils.Panic;
import top.guoziyang.mydb.backend.utils.RandomUtil;

public class PageCacheTest {

    static Random random = new SecureRandom();

    //单线程测试
    //关闭缓存池后再次打开，逐页校验每页首字节是否和原来一致 → 检查写入/持久化是否正常。
    @Test
    public void testPageCache() throws Exception {
        //接口工厂方法 PageCache 的工厂方法
        //PageCache pc = PageCache.create("/tmp/pcacher_simple_test0", PageCache.PAGE_SIZE * 50);
        PageCache pc = PageCache.create("D:\\java_project\\MYDB-master\\tmp\\pcacher_simple_test0", PageCache.PAGE_SIZE * 50);
       // 新建100页，每页首字节设置成i，用来后面校验
        for(int i = 0 ; i < 100; i ++) {
            byte[] tmp = new byte[PageCache.PAGE_SIZE];
            tmp[0] = (byte)i;
            int pgno = pc.newPage(tmp);
            Page pg = pc.getPage(pgno);
            pg.setDirty(true);
            pg.release();
        }
        pc.close();

        //pc = PageCache.open("/tmp/pcacher_simple_test0", PageCache.PAGE_SIZE * 50);
        pc = PageCache.open("D:\\java_project\\MYDB-master\\tmp\\pcacher_simple_test0", PageCache.PAGE_SIZE * 50);

        for(int i = 1; i <= 100; i ++) {
            Page pg = pc.getPage(i);
            assert pg.getData()[0] == (byte)i-1;
            //成立的话就继续往下走 不成立的话 就抛异常
            pg.release();
        }
        pc.close();
        //删除测试的文件
       // assert new File("/tmp/pcacher_simple_test0.db").delete();
        assert new File("D:\\\\java_project\\\\MYDB-master\\\\tmp\\\\pcacher_simple_test0.db").delete();
        //1️⃣ new File(...) → 创建一个 Java File 对象，并不是在磁盘上“创建”一个新文件，而是创建一个代表指定路径的文件描述符。
        //2️⃣ 调用 .delete() → 尝试删除该路径指向的文件，并返回是否删除成功（true/false）。
        //3️⃣ assert ... → 用断言保证删除成功，如果失败（返回false），说明文件没被成功删除，会抛出 AssertionError。
    }

    private PageCache pc1;
    private CountDownLatch cdl1;
    private AtomicInteger noPages1;
    //用200个线程同时对缓存池做
    //插入和随机访问操作。
    //目的是验证 PageCache 在高并发情况下能正确运行、不出错或死锁。
    @Test
    public void testPageCacheMultiSimple() throws Exception {
      pc1 = PageCache.create("D:\\java_project\\MYDB-master\\tmp\\pcacher_simple_test1", PageCache.PAGE_SIZE * 50);
        //pc1 = PageCache.create("D:\\java_project\\MYDB-master\\tmp\\pcacher_simple_test1", PageCache.PAGE_SIZE * 500);
       // 2. 创建 CountDownLatch(200) 用于等待200个线程完成任务
        cdl1 = new CountDownLatch(200);
        // 3. 创建 AtomicInteger 记录已创建页面数量
        noPages1 = new AtomicInteger(0);
        for(int i = 0; i < 200; i ++) {
            int id = i;
            Runnable r = () -> {
                try {
                    worker1(id);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            };
            new Thread(r).run();
        }
        cdl1.await();
        pc1.close(); // 确保PageCache关闭，释放文件句柄
        assert new File("D:\\java_project\\MYDB-master\\tmp\\pcacher_simple_test1.db").delete();
    }

    private void worker1(int id) throws InterruptedException {
        for(int i = 0; i < 80; i ++) {
            //启动200个线程（同时进行），每个线程循环执行80次，总共16,000次操作。
            int op = Math.abs(random.nextInt() % 20);
            //每次循环：
            //5%概率新建一个页面（向PageCache插入数据）。
            //95%概率随机读取已创建的页面。
            if(op == 0) {
                //新建 页面
                byte[] data = RandomUtil.randomBytes(PageCache.PAGE_SIZE); // 生成一页随机数据
                int pgno = pc1.newPage(data);//返回页号  在缓存池和磁盘各新增了数据页 pgno+1 但是noPages1没有加
                Page pg = null;
                try {
                    pg = pc1.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                noPages1.incrementAndGet();
                pg.release();
            } else if(op < 20) {
                //随机读取已有页面
                int mod = noPages1.intValue();//intValue() 方法的作用是返回 AtomicInteger 当前的整数值
                if(mod == 0) {
                    continue;
                }
                int pgno = Math.abs(random.nextInt()) % mod + 1; //% mod 保证页号在0到mod-1之间。 +1是因为数据库页号从1开始
                Page pg = null;
                try {
                    pg = pc1.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                pg.release();
            }

        }
        cdl1.countDown();
    }


    private PageCache pc2, mpc;
    private CountDownLatch cdl2;
    private AtomicInteger noPages2;
    private Lock lockNew;
    //多线程压力测试
    //不仅是并发地对一个 PageCache（pc2）进行新建、读取、更新操作，
    //还同时对一个“理想缓存”——MockPageCache（mpc）做同步操作，通过对比来验证真实 PageCache 在高并发情况下的正确性。

    @Test
    public void testPageCacheMulti() throws InterruptedException {
        pc2 = PageCache.create("D:\\java_project\\MYDB-master\\tmp\\pcacher_multi_test", PageCache.PAGE_SIZE * 100);
        mpc = new MockPageCache();
        lockNew = new ReentrantLock();

       // cdl2 = new CountDownLatch(30);
        cdl2 = new CountDownLatch(200);
        noPages2 = new AtomicInteger(0);

        for(int i = 0; i < 200; i ++) {
            int id = i;
            Runnable r = () -> worker2(id);
            new Thread(r).run();
        }
        cdl2.await();
        pc2.close(); // 确保PageCache关闭，释放文件句柄
        mpc.close(); // 确保PageCache关闭，释放文件句柄
        assert new File("D:\\java_project\\MYDB-master\\tmp\\pcacher_multi_test.db").delete();
    }

    private void worker2(int id) {
        for(int i = 0; i < 100; i ++) { // 每个线程循环执行1000次，总30线程×1000=30000次
            int op = Math.abs(random.nextInt() % 20);
            //随机决定每次循环做什么：
            //op == 0 → 5%概率新建页面
            //0 < op < 10 → 45%概率做一致性校验
            //op >= 10 → 50%概率做更新
            if(op == 0) {
                //✅ 目的：确保真实PageCache和MockPageCache内容、页号保持一致。
                // new page
                byte[] data = RandomUtil.randomBytes(PageCache.PAGE_SIZE);
                lockNew.lock();
                //同时操作 两个不同的缓存池：pc2（真实） 和 mpc（Mock）。
                //必须保证在 同一次操作 里：
                //pc2 和 mpc 分配出的页面编号（pgno、mpgno）是同步的、相等的。
                int pgno = pc2.newPage(data);
                int mpgno = mpc.newPage(data);
                assert pgno == mpgno;  // 校验两者页号一致
                lockNew.unlock();
                noPages2.incrementAndGet(); // 累加总页面数
            } else if(op < 10) {
                // check
                int mod = noPages2.intValue();
                if(mod == 0) continue;
                int pgno = Math.abs(random.nextInt()) % mod + 1; // 随机选1~mod范围内的页
                Page pg = null, mpg = null;
                try {
                    pg = pc2.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                try {
                    mpg = mpc.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                pg.lock(); // 锁定真实页面
                assert Arrays.equals(mpg.getData(), pg.getData());// 比较两者内容一致
                pg.unlock();
                pg.release();
            } else {
                //验证真实PageCache和MockPageCache在并发读下内容一致。
                // update
                int mod = noPages2.intValue();
                if(mod == 0) continue;
                int pgno = Math.abs(random.nextInt()) % mod + 1;
                Page pg = null, mpg = null;
                try {
                    pg = pc2.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                try {
                    mpg = mpc.getPage(pgno);
                } catch (Exception e) {
                    Panic.panic(e);
                }
                byte[] newData = RandomUtil.randomBytes(PageCache.PAGE_SIZE);// 生成新的随机数据
                
                pg.lock();
                mpg.setDirty(true);
                for(int j = 0; j < PageCache.PAGE_SIZE; j ++) {
                    mpg.getData()[j] = newData[j];// 修改Mock页内容
                }
                pg.setDirty(true);
                for(int j = 0; j < PageCache.PAGE_SIZE; j ++) {
                    pg.getData()[j] = newData[j];
                }
                pg.unlock();
                pg.release();
            }
        }
        cdl2.countDown();
    }
}
