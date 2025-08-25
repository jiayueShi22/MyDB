package top.shijiayue.mydb.backend.vm;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.backend.common.AbstractCache;
import top.shijiayue.mydb.backend.dm.DataManager;
import top.shijiayue.mydb.backend.tm.TransactionManager;
import top.shijiayue.mydb.backend.tm.TransactionManagerImpl;
import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.common.Error;

public class VersionManagerImpl extends AbstractCache<Entry> implements VersionManager {
//继承了 AbstractCache<Entry>：说明它有缓存能力，能缓存 Entry 数据项。
    TransactionManager tm;// 管理事务的生命周期 事务管理器，负责管理事务的生命周期（begin、commit、abort）。
    //用它来判断事务是否已提交、是否存在等（在 Visibility 中经常用到）。
    DataManager dm;  // 数据层，负责数据的存取
    Map<Long, Transaction> activeTransaction; // 活跃事务表（xid -> Transaction 对象） 记录当前系统中正在运行的事务。
    //被 read()、insert()、delete() 等操作用来获取事务信息。
    Lock lock;//线程级别的互斥锁，用于保护 activeTransaction 等共享数据结构。
    LockTable lt; // 锁表，控制并发读写、阻塞与死锁检测

    public VersionManagerImpl(TransactionManager tm, DataManager dm) {
        super(0);// cache 初始化
        this.tm = tm;//用它来判断事务是否已提交、是否存在等（在 Visibility 中经常用到）。
        this.dm = dm;//在插入数据（insert）或读取数据（get）时，会调用 dm.insert() 或 dm.read()。
        this.activeTransaction = new HashMap<>();//记录当前系统中正在运行的事务。
        //初始化系统中的一个“超级事务”，并加入活跃事务表中。
        activeTransaction.put(TransactionManagerImpl.SUPER_XID, Transaction.newTransaction(TransactionManagerImpl.SUPER_XID, 0, null));
        this.lock = new ReentrantLock();
        this.lt = new LockTable();
    }

    //事务读数据，先获取该事物的对象，再获取数据entry，再看事务对该数据可不可见
    @Override
    public byte[] read(long xid, long uid) throws Exception {
        lock.lock();
        Transaction t = activeTransaction.get(xid);//拿到当前事务对象（注意要加锁防止并发读写）；
        lock.unlock();

        if(t.err != null) {
            throw t.err;//如果该事务之前已被标记为异常（如并发冲突），直接抛出异常。
        }

        Entry entry = null;
        try {
            entry = super.get(uid);// 从缓存或DM加载 Entry
        } catch(Exception e) {
            if(e == Error.NullEntryException) {
                return null;
            } else {
                throw e;
            }
        }
        try {
            if(Visibility.isVisible(tm, t, entry)) {
                return entry.data();// 可见就返回内容
            } else {
                return null;
            }
        } finally {
            entry.release();//不论是否成功，都释放 entry（类似缓存引用释放）。
        }
    }

    @Override
    public long insert(long xid, byte[] data) throws Exception {
        lock.lock();
        Transaction t = activeTransaction.get(xid);
        lock.unlock();

        if(t.err != null) {
            throw t.err;
        }

        byte[] raw = Entry.wrapEntryRaw(xid, data); // 构造Entry（[XMIN][XMAX][data]）
        return dm.insert(xid, raw);// 插入到底层 DataManager
    }

    @Override
    public boolean delete(long xid, long uid) throws Exception {
        lock.lock();
        Transaction t = activeTransaction.get(xid);
        lock.unlock();

        if(t.err != null) {
            throw t.err;
        }
        Entry entry = null;
        try {
            entry = super.get(uid);
        } catch(Exception e) {
            if(e == Error.NullEntryException) {
                return false;
            } else {
                throw e;
            }
        }
        try {
            if(!Visibility.isVisible(tm, t, entry)) {
                return false;//不可见就不能删（保护隔离性）。
            }
            Lock l = null;
            try {
                l = lt.add(xid, uid);// 加锁，可能阻塞
            } catch(Exception e) {
                t.err = Error.ConcurrentUpdateException;//；若死锁或冲突，则回滚当前事务。
                internAbort(xid, true);
                t.autoAborted = true;
                throw t.err;
            }
            if(l != null) {
                l.lock();
                l.unlock();
            }

            //检查是不是自己删过了
            if(entry.getXmax() == xid) {
                return false;//如果这条数据已经被当前事务 xid标记为删除（XMAX 就是它自己），那说明你已经删过了，就不再重复删除，返回 false。
            }

            //检查是不是别人删过了
            //🔁 用于防止幻读或不可重复读导致的逻辑错误。
            if(Visibility.isVersionSkip(tm, t, entry)) {
                t.err = Error.ConcurrentUpdateException;
                internAbort(xid, true);
                t.autoAborted = true;
                throw t.err;
            }

            //直接删除
            entry.setXmax(xid);
            return true;

        } finally {
            entry.release();
        }
    }

    @Override
    public long begin(int level) {
        lock.lock();
        try {
            long xid = tm.begin();// 调用 TM 分配事务号
            Transaction t = Transaction.newTransaction(xid, level, activeTransaction);
            activeTransaction.put(xid, t);// 注册进活跃事务表
            return xid;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void commit(long xid) throws Exception {
        lock.lock();
        Transaction t = activeTransaction.get(xid);
        lock.unlock();

        try {
            if(t.err != null) {
                throw t.err;
            }
        } catch(NullPointerException n) {
            System.out.println(xid);
            System.out.println(activeTransaction.keySet());
            Panic.panic(n);
        }

        lock.lock();
        activeTransaction.remove(xid); // 从活跃表移除
        lock.unlock();

        lt.remove(xid);
        tm.commit(xid); // 写入 commit 日志
    }

    @Override
    public void abort(long xid) {
        internAbort(xid, false);
    }

    //处理事务回滚的内部方法
    //autoAborted：是否是自动回滚（比如因为并发冲突或死锁而触发的回滚）。
    private void internAbort(long xid, boolean autoAborted) {
        lock.lock();
        Transaction t = activeTransaction.get(xid);
        if(!autoAborted) {
            activeTransaction.remove(xid);
        }
        lock.unlock();

        if(t.autoAborted) return;//专门防止 internAbort() 被多次调用 的。
        //如果这个事务早已被标记为自动中止（autoAborted = true），说明之前已经做过 abort 的清理操作。
        //直接返回，避免重复处理。
        lt.remove(xid);
        tm.abort(xid);
    }


    //对上层开放的手动释放接口。 只是减少引用次数，而不是完全释放
    public void releaseEntry(Entry entry) {
        super.release(entry.getUid());
    }
    //继承自 AbstractCache）
    @Override
    protected Entry getForCache(long uid) throws Exception {
        Entry entry = Entry.loadEntry(this, uid);
        if(entry == null) {
            throw Error.NullEntryException;
        }
        return entry;
    }
    //继承自 AbstractCache）
    //这是在引用计数归零时由缓存框架自动调用的钩子方法。
    //
    //它真正负责把数据从内存中清理掉。 完全释放
    @Override
    protected void releaseForCache(Entry entry) {
        entry.remove();
    }
    
}
