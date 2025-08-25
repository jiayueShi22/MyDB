package top.shijiayue.mydb.backend.common;

import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.common.Error;

/**
 * AbstractCache 实现了一个引用计数策略的缓存
 */
//是一个抽象类，内部有两个抽象方法，留给实现类去实现具体的操作
    //T可以用任何类名替代，如 User、DataItem、Page
public abstract class AbstractCache<T> {
    private HashMap<Long, T> cache;                     // 实际缓存的数据

    //有几个线程正在使用这个资源”
    private HashMap<Long, Integer> references;          // 元素的引用个数

    //表示某个资源是否当前正在被加载
    private HashMap<Long, Boolean> getting;             // 正在获取某资源的线程

    private int maxResource;                            // 缓存的最大缓存资源数
    private int count = 0;                              // 缓存中元素的个数
    private Lock lock;

    public AbstractCache(int maxResource) {
        this.maxResource = maxResource;// 参数名和成员变量名重名了，必须用 this
        //定义了三个键值对，分别表示实际缓存数据，数据的引用个数，数据是否正在被获取
        cache = new HashMap<>();// // 没有重名，直接赋值
        references = new HashMap<>();
        getting = new HashMap<>();
        lock = new ReentrantLock();
    }


    //✅ lock 是全局门锁：防止多个线程同时改共享数据。
    //✅ getting 是一个“告示牌”：告诉别人“这个资源有人在搞了”。
    //get方法获取资源 先从缓存池中获取，没有的话就从数据源获取，
    //如果有线程正在使用这个资源，就等待他释放为止
    //get方法暂时还是获取资源，还没开始操作资源
    protected T get(long key) throws Exception {
        while(true) { //进入“自旋”循环，直到成功拿到资源才 break
            lock.lock();
            if(getting.containsKey(key)) {
                //任何线程要去加载前，都会先把 key 放到 getting，其他线程看到后就乖乖等待。
                //有线程正在从数据源（比如磁盘）获取这个资源，不能有多个线程同时从磁盘加载同一份资源，浪费！
                // 如果返回true 请求的资源正在被其他线程获取
                lock.unlock();
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    e.printStackTrace();
                    continue;//被中断就直接再次尝试
                }
                continue;//等了1s后继续尝试
            }
            //如果没有线程正在使用这个资源 就尝试获取
            if(cache.containsKey(key)) {
                // 资源在缓存中，直接返回
                // 返回给调用 get() 方法的模块或线程。
                T obj = cache.get(key);//返回与指定 key 所关联的 value。，取出资源对象（不需要重新加载）
                references.put(key, references.get(key) + 1);//把这个资源的引用数 +1，表示又有一个线程要用它
                lock.unlock();
                return obj;
            }

            //缓存池中没有该资源，需要从磁盘获取
            // 尝试获取该资源
            if(maxResource > 0 && count == maxResource) {
                lock.unlock();
                throw Error.CacheFullException;//缓存池满了 直接报错
            }
            count ++;
            getting.put(key, true);//getting 中注册一下，该线程准备从数据源获取资源了。但还没返回数据！
            lock.unlock();
            break;
        }
          //获取资源
        T obj = null;
        try {
            //把加载进来的资源放进缓存中
            obj = getForCache(key);//不加锁是因为之前getting.put(key, true);
        } catch(Exception e) {
            lock.lock();
            count --;
            getting.remove(key);
            lock.unlock();
            throw e;
        }

        lock.lock();
        getting.remove(key);
        cache.put(key, obj);
        references.put(key, 1);
        lock.unlock();
        
        return obj;
    }

    /**
     * 强行释放一个缓存
     * ✅ 我用完这个资源了，不需要继续占用了，
     * ❗请你（缓存系统）检查是否还要保留它，如果没人用了，就可以从缓存里删掉了。
     */
    protected void release(long key) {
        lock.lock();
        try {
            int ref = references.get(key)-1;
            if(ref == 0) {
                T obj = cache.get(key);
                releaseForCache(obj);
                references.remove(key);
                cache.remove(key);
                count --; //缓存中元素的个数
            } else {
                references.put(key, ref);//如果还有其他线程在用这个资源（ref > 0），就仅更新引用次数。
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * 关闭缓存，写回所有资源
     */
    protected void close() {
        lock.lock();
        try {
            Set<Long> keys = cache.keySet(); //获取所有缓存资源的 key（编号）
            for (long key : keys) {
                T obj = cache.get(key);
                releaseForCache(obj);
                references.remove(key);
                cache.remove(key);
            }
        } finally {
            lock.unlock();
        }
    }


    /**
     * 当资源不在缓存时的获取行为  从磁盘中调进缓存中
     */
    protected abstract T getForCache(long key) throws Exception;
    /**
     * 当资源被驱逐时的写回行为
     * 如果你对某个数据页做了修改，但还没保存进磁盘，这时候被驱逐了，
     * 就必须在 releaseForCache() 里把它写回磁盘（写回日志、刷盘等）。
     */
    protected abstract void releaseForCache(T obj);
}
