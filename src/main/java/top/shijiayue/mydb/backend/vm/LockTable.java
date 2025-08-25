package top.shijiayue.mydb.backend.vm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.common.Error;

/**
 * 维护了一个依赖等待图，以进行死锁检测
 */
public class LockTable {
    
    private Map<Long, List<Long>> x2u;  // 某个XID已经获得的资源的UID列表
    private Map<Long, Long> u2x;        // UID被某个XID持有
    private Map<Long, List<Long>> wait; // 正在等待UID的XID列表 记录每个资源（UID）上有哪些事务正在等待它
    private Map<Long, Lock> waitLock;   // 正在等待资源的XID的锁 记录某个事务在等待某个资源时，所挂起的 Java Lock 对象（用于线程挂起等待）
   //这个 Map 记录了所有当前正在等待资源的事务，以及它们被挂起的“锁”。
    //Key：事务 ID（XID）
   //Value：一个线程等待时会阻塞在上面的 Lock 对象
    private Map<Long, Long> waitU;      // XID正在等待的UID 记录每个事务当前正在等待的 UID
    private Lock lock;

    public LockTable() {
        x2u = new HashMap<>();
        u2x = new HashMap<>();
        wait = new HashMap<>();
        waitLock = new HashMap<>();
        waitU = new HashMap<>();
        lock = new ReentrantLock();
    }

    // 不需要等待则返回null，否则返回锁对象
    // 会造成死锁则抛出异常
    //xid: 请求加锁的事务 ID
    //uid: 想要加锁的资源 ID（例如数据页的地址）
    //返回值是：
   // 这里的null是不是这个事务暂时占有了这个资源，可以对他进行操作？   yes
    //null: 表示事务加锁成功，不需要等待
    //Lock: 表示需要等待，线程需要挂起，返回一个挂起用的锁对象
    public Lock add(long xid, long uid) throws Exception {
        lock.lock();
        try {
            if(isInList(x2u, xid, uid)) {
                return null;//如果这个事务已经持有这个资源（可重入锁），不需要加锁，也不需要等待，直接返回 null。
            }
            if(!u2x.containsKey(uid)) {//资源没人持有
                u2x.put(uid, xid); // 标记这个资源现在属于这个事务
                putIntoList(x2u, xid, uid);// 事务也更新记录它现在持有哪些资源
                return null;
            }
            waitU.put(xid, uid); // 标记当前事务在等哪个资源
            //putIntoList(wait, xid, uid);
            putIntoList(wait, uid, xid);// 把事务加入资源的等待队列
            if(hasDeadLock()) {
                waitU.remove(xid); // 清理刚才登记的等待信息
                removeFromList(wait, uid, xid);// 从等待队列移除
                throw Error.DeadlockException;
            }
            //生成挂起锁，准备阻塞当前线程
            Lock l = new ReentrantLock();// 为当前事务准备一个挂起锁
            l.lock();
            waitLock.put(xid, l); // 存入 Map，便于释放资源时唤醒
            return l;// 告诉上层：你现在需要等，等完再来

        } finally {
            lock.unlock();
        }
    }

    //当某个事务 xid 结束/中止/释放资源 时，从锁表中彻底清理这个事务的锁信息，并唤醒其他等待它资源的事务。
    //由上层调用 在一个事务 commit 或者 abort 时，就可以释放所有它持有的锁，并将自身从等待图中删除。
    public void remove(long xid) {
        lock.lock();
        try {
            List<Long> l = x2u.get(xid);
            if(l != null) {
                while(l.size() > 0) {
                    Long uid = l.remove(0);
                    selectNewXID(uid);//为这个资源选择下一个等待的事务 → 并唤醒它。
                }
            }
            waitU.remove(xid);
            x2u.remove(xid);
            waitLock.remove(xid);

        } finally {
            lock.unlock();
        }
    }

    // 从等待队列中选择一个xid来占用uid
    private void selectNewXID(long uid) {
        u2x.remove(uid);//资源 uid 现在空出来了（原来的事务已经释放），先从“资源被谁持有”的表 u2x 中删掉。
        List<Long> l = wait.get(uid);//查找等待这个资源 uid 的所有事务列表。
        if(l == null) return;
        assert l.size() > 0;

        while(l.size() > 0) {
            long xid = l.remove(0);//从等待队列中一个个取出等待的事务（FIFO 先进先出），试着找一个可以唤醒的事务。
            if(!waitLock.containsKey(xid)) {//如果这个事务虽然在等资源，但已经被取消或终止了（不在 waitLock 里），就跳过，找下一个。
                continue;
            } else {
                u2x.put(uid, xid);//现在选中了这个事务 → 正式把 uid 分配给它（更新持有者表）。
                Lock lo = waitLock.remove(xid);//从挂起锁表中把它的“挂起锁”取出来（准备唤醒它）。
                waitU.remove(xid);//清理掉等待记录。
                lo.unlock();//解锁挂起锁，唤醒线程！
                break;
            }
        }

        if(l.size() == 0) wait.remove(uid);//如果等待队列空了，把整个队列删掉
    }

    private Map<Long, Integer> xidStamp;//xidStamp 是一个 Map，记录每个事务被哪一轮 DFS（哪个 stamp）访问过。
    private int stamp;//stamp 是当前 DFS 搜索路径的“编号”。

    //判断系统中是否存在死锁
    //构建事务等待图，用 DFS 深度优先搜索是否存在“环（Cycle）
    //对所有“持有资源的事务”都试一遍，看有没有形成环（也就是死锁）。
    private boolean hasDeadLock() {
        xidStamp = new HashMap<>();
        stamp = 1;//开始搜索
        for(long xid : x2u.keySet()) { //只有正在持有资源的事务，才可能出现在“等待图”里。所以我们只对这些事务做死锁检测
            Integer s = xidStamp.get(xid);
            if(s != null && s > 0) {
                continue;//如果这个事务之前的 DFS 路径中已经走过了，就不要再从它开始搜索一遍了，跳过，避免重复！
            }
            stamp ++;
            if(dfs(xid)) {
                return true;
            }
        }
        return false;
    }

    //DFS（Depth-First Search，深度优先搜索）是一种图的遍历算法：
    //从一个点出发，一路走到底，遇到分支就往下探，直到走不通为止，然后回头换路继续。
    //从某个事务 xid 出发，在等待图中看是否会“走回来”到自己，形成“环”
    private boolean dfs(long xid) {//这是一个递归函数，从事务 xid 出发往下找它在等谁，一路找下去，看最终会不会又走回自己（成环）。
        Integer stp = xidStamp.get(xid);//查询这个事务 `xid` 当前是否已经被访问过。
        if(stp != null && stp == stamp) {
            return true;
        }
        if(stp != null && stp < stamp) {
            return false;//以前的 DFS 走过的，不在当前路径中 → 不用担心，不构成死锁 → 跳过。
        }
        xidStamp.put(xid, stamp);//给这个事务打个标记：你已经被当前路径访问过了（避免以后重复访问）。

        Long uid = waitU.get(xid);
        if(uid == null) return false;
        Long x = u2x.get(uid);
        assert x != null;
        return dfs(x);//继续递归搜索。
    }

    private void removeFromList(Map<Long, List<Long>> listMap, long uid0, long uid1) {
        List<Long> l = listMap.get(uid0);
        if(l == null) return;
        Iterator<Long> i = l.iterator();
        while(i.hasNext()) {
            long e = i.next();
            if(e == uid1) {
                i.remove();
                break;
            }
        }
        if(l.size() == 0) {
            listMap.remove(uid0);
        }
    }

    private void putIntoList(Map<Long, List<Long>> listMap, long uid0, long uid1) {
        if(!listMap.containsKey(uid0)) {
            listMap.put(uid0, new ArrayList<>());
        }
        listMap.get(uid0).add(0, uid1);//每次插入都在开头，而不是尾部。
    }

    //用于判断某个 Map<Long, List<Long>> 中的某个键（uid0）对应的列表里，是否包含指定的值（uid1）。
    private boolean isInList(Map<Long, List<Long>> listMap, long uid0, long uid1) {
        List<Long> l = listMap.get(uid0);
        if(l == null) return false;
        //遍历这个列表；
        //如果列表中有一个元素 e == uid1，说明找到了，返回 true。
        Iterator<Long> i = l.iterator();//迭代器接口，可以用来 逐个遍历集合中的元素。
        while(i.hasNext()) {//判断是否还有“下一个元素”。
            long e = i.next();
            if(e == uid1) {
                return true;
            }
        }
        return false;
    }

}
