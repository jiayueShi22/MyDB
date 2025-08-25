package top.shijiayue.mydb.backend.tm;
//用于测试上层模块用。
public class MockTransactionManager implements TransactionManager {
//是一个 假的 TM 实现类，主要目的是：
//
//✅ 在测试 DM / VM / TBM 等上层模块时，
//✅ 可以「跳过」TM 的复杂实现，
//✅ 用它来“冒充”一个事务管理器，让测试专注于上层逻辑本身。
    @Override
    public long begin() {
        return 0;
    }

    @Override
    public void commit(long xid) {}

    @Override
    public void abort(long xid) {}

    @Override
    public boolean isActive(long xid) {
        return false;
    }

    @Override
    public boolean isCommitted(long xid) {
        return false;
    }

    @Override
    public boolean isAborted(long xid) {
        return false;
    }

    @Override
    public void close() {}
    
}
