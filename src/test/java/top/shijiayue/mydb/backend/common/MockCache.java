package top.guoziyang.mydb.backend.common;

public class MockCache extends AbstractCache<Long> {
   // 类继承了 AbstractCache<Long>
    //为了方便测试，没有访问磁盘，不用真实加载资源，直接返回 key 本身。
    public MockCache() {
        super(50);
    }

    @Override
    protected Long getForCache(long key) throws Exception {
        return key;// 模拟：要的资源就是 key 自己
    }

    @Override
    protected void releaseForCache(Long obj) {
        // 不做任何写回操作，模拟场景
    }
    
}
