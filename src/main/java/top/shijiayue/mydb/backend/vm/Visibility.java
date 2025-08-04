package top.guoziyang.mydb.backend.vm;

import top.guoziyang.mydb.backend.tm.TransactionManager;

//负责判断一条记录对某个事务是否可见，以及是否发生了版本跳跃（Version Skip）。
public class Visibility {
    //🔁 用途：防止幻读与跳跃读取。
    //如果判定为true 就回滚
    public static boolean isVersionSkip(TransactionManager tm, Transaction t, Entry e) {
        long xmax = e.getXmax();//获取这条记录的 XMAX，即删除它的事务 ID。
        if(t.level == 0) {
            return false;//如果当前事务是 读已提交（RC）级别（level 0），则没有“版本跳跃”问题，直接返回 false。
        } else {
            //对于 RR（可重复读）级别：
            //如果 xmax 是已提交的事务，且：
            //要么 xmax > 当前事务ID（即：该删除发生在之后的事务）；
            //要么 xmax 在当前事务的快照里（表示并发事务）；
            //则判定为版本跳跃，返回 true。

            return tm.isCommitted(xmax) && (xmax > t.xid || t.isInSnapshot(xmax));
        }
    }


    //判断某个事物是否可见某条数据 （entry+t）
    public static boolean isVisible(TransactionManager tm, Transaction t, Entry e) {
        if(t.level == 0) {
            return readCommitted(tm, t, e);
        } else {
            return repeatableRead(tm, t, e);
        }
    }

    private static boolean readCommitted(TransactionManager tm, Transaction t, Entry e) {
        long xid = t.xid;
        long xmin = e.getXmin();
        long xmax = e.getXmax();
        if(xmin == xid && xmax == 0) return true;
//如果这条记录是当前事务自己创建的，且还没被删除，则可见 ✅。
        if(tm.isCommitted(xmin)) {
            if(xmax == 0) return true;
            if(xmax != xid) {
                if(!tm.isCommitted(xmax)) {
                    return true;//如果 XMAX 不是当前事务，且该删除操作还没提交 → 也算“未删除”，可见 ✅。
                }
            }
        }
        return false;
    }

    private static boolean repeatableRead(TransactionManager tm, Transaction t, Entry e) {
        long xid = t.xid;
        long xmin = e.getXmin();
        long xmax = e.getXmax();
        if(xmin == xid && xmax == 0) return true;

        if(tm.isCommitted(xmin) && xmin < xid && !t.isInSnapshot(xmin)) {
            if(xmax == 0) return true;
            if(xmax != xid) {
                if(!tm.isCommitted(xmax) || xmax > xid || t.isInSnapshot(xmax)) {
                    return true;
                }
            }
        }
        return false;
    }

}
