package top.shijiayue.mydb.backend.vm;

import java.util.HashMap;
import java.util.Map;

import top.shijiayue.mydb.backend.tm.TransactionManagerImpl;

// vm对一个事务的抽象
public class Transaction {
    public long xid;//用于记录谁创建了 Entry（XMIN）、谁删除了 Entry（XMAX）等。
    public int level;//0 = 读已提交（Read Committed, RC）
                     //1 = 可重复读（Repeatable Read, RR）
                     // 决定使用哪种可见性判断规则。
    public Map<Long, Boolean> snapshot;//事务快照，用于可重复读隔离级别（RR）：
    //保存事务开始时，系统中所有活跃事务的 ID；
    //用于判断一个 Entry 是不是被并发事务创建/删除的；
    public Exception err;//用于记录当前事务的错误状态（可为空）；
    //如果该事务执行中发生异常，可通过这里存储以便处理或中止。
    public boolean autoAborted;//是否被系统自动中止；
   // 比如由于死锁、崩溃、冲突等，系统自动将事务标记为中止。

    //✅ 静态方法：创建事务对象
    public static Transaction newTransaction(long xid, int level, Map<Long, Transaction> active) {
        Transaction t = new Transaction();
        t.xid = xid;
        t.level = level;
        if(level != 0) {
            t.snapshot = new HashMap<>();
            for(Long x : active.keySet()) {
                t.snapshot.put(x, true);
            }
        }
        return t;
    }

    //✅ 判断方法：事务是否在快照中
    public boolean isInSnapshot(long xid) {
        if(xid == TransactionManagerImpl.SUPER_XID) {
            return false;
        }
        return snapshot.containsKey(xid);
    }
}
