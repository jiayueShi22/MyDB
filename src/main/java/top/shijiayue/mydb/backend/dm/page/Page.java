package top.guoziyang.mydb.backend.dm.page;
//（最底层：单个内存页）
public interface Page {
    void lock();
    void unlock();
    void release();//释放页面
    //setDirty(true/false) 标记自己是否被修改过
    //isDirty() 让 PageCache 判断该页是否需要刷盘
    void setDirty(boolean dirty);
    boolean isDirty();
    int getPageNumber();
    byte[] getData();//真正的 8 KB 数据区
}
