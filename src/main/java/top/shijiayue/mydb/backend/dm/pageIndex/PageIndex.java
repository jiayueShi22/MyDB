package top.shijiayue.mydb.backend.dm.pageIndex;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.backend.dm.pageCache.PageCache;

//PageIndex 是针对整个数据库的所有页面的！
//数据库里只维护一个全局唯一的 PageIndex；
//它管理所有页面的空闲空间信息；
//当数据库需要插入数据时，会通过这个唯一的 PageIndex 来：
//快速找到「哪个页面还有足够空间」；
//或者确定「当前没有合适页面，需要新建页面」。
public class PageIndex {
    // 将一页划成40个区间
    private static final int INTERVALS_NO = 40;  //8192/40=204.8
    //每个区间204个字节
    private static final int THRESHOLD = PageCache.PAGE_SIZE / INTERVALS_NO;

    private Lock lock;
    private List<PageInfo>[] lists;//里面每个对象都是PageInfo对象 是一个数组的数组
    //lists[0] → 保存所有剩余空间在 (0 ~ THRESHOLD) 范围的页面；
    //lists[1] → 保存剩余空间在 (THRESHOLD ~ 2*THRESHOLD) 的页面；
    //...
    //lists[40] → 保存剩余空间大于等于 40*THRESHOLD 的页面。

    @SuppressWarnings("unchecked")//告诉编译器「请不要在这行代码上输出 unchecked 警告」。
    public PageIndex() {
        lock = new ReentrantLock();
        lists = new List[INTERVALS_NO+1];//lists 有 INTERVALS_NO+1 个元素；
        for (int i = 0; i < INTERVALS_NO+1; i ++) {
            lists[i] = new ArrayList<>();// 每个区间初始化为一个空的List
            //lists[1] 是一个 List<PageInfo>，专门用来保存「所有剩余空间落在 204~408 之间的页面」；
            //假设：
            //页号5：剩余300字节 → 在204~408 → 加入 lists[1]
            //页号8：剩余220字节 → 也在204~408 → 加入 lists[1]
            //页号12：剩余405字节 → 仍在204~408 → 加入 lists[1]
            //此时：
//            lists[1] = [
//            PageInfo(pgno=5, freeSpace=300),
//                    PageInfo(pgno=8, freeSpace=220),
//                    PageInfo(pgno=12, freeSpace=405)
//];
            //当需要插入300字节数据时：
            //会调用 select(300)；
            //它计算所需区间：300/204=1.4 → number=1~2
            //从 lists[2] 或 lists[1] 往上找第一个有页面的列表；
            //找到 lists[1] 有页面，就从 lists[1] 取出第一个页面（比如页号5）并返回。

        }
    }

    public void add(int pgno, int freeSpace) {
        lock.lock();
        try {
            int number = freeSpace / THRESHOLD;// 2️⃣ 计算 freeSpace 所属的区间编号 即看看还剩下多少字节可用
            lists[number].add(new PageInfo(pgno, freeSpace)); // 把当前页面的页号 pgno 和空闲空间 freeSpace 打包成一个 PageInfo 对象；
            //并放入 PageIndex 中的第 number 个区间列表里（lists[number]）。
        } finally {
            lock.unlock();
        }
    }

    //spaceSize 表示所需要容纳多少空间
    public PageInfo select(int spaceSize) {
        lock.lock();
        try {
            int number = spaceSize / THRESHOLD; // 根据要插入的数据大小确定最小可用区间
            if(number < INTERVALS_NO) number ++;// 向上取一个区间，保证空间够用
            while(number <= INTERVALS_NO) { // 从当前区间往上找
                if(lists[number].size() == 0) { // 如果该区间没有可用页面
                    number ++;
                    continue;
                }
                return lists[number].remove(0);// 找到合适的可用页面并返回 就是lists[number]里的第一个页面
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

}
