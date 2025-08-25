package top.shijiayue.mydb.backend.im;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.shijiayue.mydb.backend.common.SubArray;
import top.shijiayue.mydb.backend.dm.DataManager;
import top.shijiayue.mydb.backend.dm.dataItem.DataItem;
import top.shijiayue.mydb.backend.im.Node.InsertAndSplitRes;
import top.shijiayue.mydb.backend.im.Node.LeafSearchRangeRes;
import top.shijiayue.mydb.backend.im.Node.SearchNextRes;
import top.shijiayue.mydb.backend.tm.TransactionManagerImpl;
import top.shijiayue.mydb.backend.utils.Parser;

//B+树索引系统的核心类 BPlusTree，它通过对磁盘中的 DataItem 做管理，支持插入和范围搜索等操作。
public class BPlusTree {
    DataManager dm;// 数据管理器，用于读写磁盘页、插入记录等
    long bootUid; // 根节点的引用存在 bootDataItem 中，该字段指向 bootDataItem 本身
    DataItem bootDataItem;// 根节点的引用所在页，页中的前 8 字节表示根节点 uid
   //相当于单独存一个“入口记录”），返回的 UID 就是整个 B+ 树的“入口地址”——我们称它为 bootUid。
    //一条“专门记录根节点 UID”的 DataItem 的 UID
    //bootUid bootDataItem根节点的“元信息”指针 用于追踪和维护 B+ 树的根节点位置，是整个索引结构的“入口”。
    Lock bootLock; // 多线程并发访问时的互斥锁

    //创建一棵新的 B+ 树，初始化一个空根节点（叶子节点），并保存其 UID。
    public static long create(DataManager dm) throws Exception {
        byte[] rawRoot = Node.newNilRootRaw();
        long rootUid = dm.insert(TransactionManagerImpl.SUPER_XID, rawRoot);
        return dm.insert(TransactionManagerImpl.SUPER_XID, Parser.long2Byte(rootUid));
    }

    //加载已有的 B+ 树结构。 根据 bootUid 重新加载”一棵 B+ 树索引实例
    public static BPlusTree load(long bootUid, DataManager dm) throws Exception {
        DataItem bootDataItem = dm.read(bootUid);//它只包含 8 字节内容：真正根节点的 UID。
        assert bootDataItem != null;
        BPlusTree t = new BPlusTree();
        t.bootUid = bootUid;
        t.dm = dm;
        t.bootDataItem = bootDataItem;//后面如果根节点变化了，我们就能修改它的 8 字节内容来指向新的根节点。
        t.bootLock = new ReentrantLock();
        return t;
    }

    //从 bootDataItem 中读取出当前 B+ 树根节点的 UID（也就是根节点在磁盘上的地址）。
    private long rootUid() {
        bootLock.lock();
        try {
            SubArray sa = bootDataItem.data();
            return Parser.parseLong(Arrays.copyOfRange(sa.raw, sa.start, sa.start+8));
        } finally {
            bootLock.unlock();
        }
    }

    // 更新 B+ 树的根节点，当旧根节点发生分裂，生成了新的根节点后，
    // 把这个新根的 UID 写入 bootDataItem 中，作为新的“入口”。
    private void updateRootUid(long left, long right, long rightKey) throws Exception {
        //left 是旧的根节点 UID（左孩子）
        //right 是新分裂出来的右孩子 UID
        //rightKey 是“分裂中间点”的 key（即新根节点要挂上去的索引值）
        bootLock.lock();
        try {
            byte[] rootRaw = Node.newRootRaw(left, right, rightKey);//创建一个新根节点
            long newRootUid = dm.insert(TransactionManagerImpl.SUPER_XID, rootRaw);
            bootDataItem.before();
            SubArray diRaw = bootDataItem.data();//长度为 8 的字节数组，用于存储 根节点 UID。
            System.arraycopy(Parser.long2Byte(newRootUid), 0, diRaw.raw, diRaw.start, 8);
            bootDataItem.after(TransactionManagerImpl.SUPER_XID);
        } finally {
            bootLock.unlock();
        }
    }

    // 递归地在 B+ 树中从某个节点出发，找到目标 key 所在的叶子节点的 UID（唯一编号）。
    //nodeUid: 当前要查找的节点的 UID（从根节点开始传入）。
    private long searchLeaf(long nodeUid, long key) throws Exception {
        Node node = Node.loadNode(this, nodeUid);
        //根据传入的 nodeUid，从磁盘中 加载该节点的数据内容（字节数组），封装成一个 Node 对象，方便操作。
        boolean isLeaf = node.isLeaf();//判断当前这个节点是不是 叶子节点。
        node.release();

        if(isLeaf) {
            return nodeUid;
            //如果当前节点是叶子节点，说明已经到底了，直接返回这个节点的 UID，表示 目标 key 应该在这个叶子节点中。
        } else {
            //调用 searchNext() 找到应该去哪个“子节点”，然后递归调用自己，直到找出叶子节点的 UID。
            long next = searchNext(nodeUid, key);
            return searchLeaf(next, key);
        }
    }

    //在当前非叶子节点中找到“key 应该去的子节点”的 UID。
    // 如果当前节点查不到并有兄弟节点，则跳去兄弟节点继续查找。
    private long searchNext(long nodeUid, long key) throws Exception {
        while(true) {
            //从磁盘中加载该节点数据，构造成一个 Node 对象。
            Node node = Node.loadNode(this, nodeUid);
            //在当前节点中执行搜索，看看 key 应该归哪个子节点。
            //这个 res 对象里有两个可能的字段：
            //res.uid: 如果当前节点能处理 key，就会返回对应的子节点 UID；
            //res.siblingUid: 如果当前节点处理不了 key，但是有右兄弟，就返回兄弟节点的 UID。
            SearchNextRes res = node.searchNext(key);
            node.release();
            //如果当前节点查到了目标子节点，直接返回这个 UID。
            if(res.uid != 0) return res.uid;
            nodeUid = res.siblingUid;
            //否则说明当前节点没找到，但是有兄弟节点。
            // 于是把 nodeUid 指向兄弟节点，下一轮 while(true) 再去加载兄弟节点，继续找。
        }
    }

    //精确查找函数
    public List<Long> search(long key) throws Exception {
        return searchRange(key, key);
    }

    //范围查找函数 用户调用该函数，想查找所有满足： leftKey <= key <= rightKey
    public List<Long> searchRange(long leftKey, long rightKey) throws Exception {
        long rootUid = rootUid();
        //从根节点出发，一路往下递归找到：
        //最早包含 leftKey 的叶子节点 uid；即：范围查找从这个叶子节点开始扫描。
        long leafUid = searchLeaf(rootUid, leftKey);
        List<Long> uids = new ArrayList<>();
        while(true) {
            Node leaf = Node.loadNode(this, leafUid);//加载当前叶子节点。
            LeafSearchRangeRes res = leaf.leafSearchRange(leftKey, rightKey);
            leaf.release();
            uids.addAll(res.uids);//把当前节点中满足条件的数据项 uid 全部加入结果集中。
            if(res.siblingUid == 0) {
                break;
            } else {
                //否则跳到右兄弟继续查找。
                leafUid = res.siblingUid;
            }
        }
        return uids;
    }

    // B+ 树中对外暴露的插入接口，用于将一个 (key, uid) 键值对插入到 B+ 树中。
    public void insert(long key, long uid) throws Exception {
        long rootUid = rootUid();
        //调用私有的递归函数 insert() 从根节点出发，尝试插入；
        InsertRes res = insert(rootUid, uid, key);
        assert res != null;
        if(res.newNode != 0) {
            //如果插入时发生了“根节点分裂”
            updateRootUid(rootUid, res.newNode, res.newKey);
        }
    }

    class InsertRes {
        long newNode, newKey;
        //   long newNode; // 如果发生分裂，这里是新节点的 UID；否则是 0。
        //    long newKey;  // 新节点的 key。
    }

    private InsertRes insert(long nodeUid, long uid, long key) throws Exception {
        Node node = Node.loadNode(this, nodeUid);
        boolean isLeaf = node.isLeaf();
        node.release();

        InsertRes res = null;
        if(isLeaf) {//调用 insertAndSplit() 实际执行插入；插入后如果触发分裂，它会返回新节点信息。
            res = insertAndSplit(nodeUid, uid, key);
        } else {//否则（非叶子节点），递归往子节点插入
            long next = searchNext(nodeUid, key);// 找到下一个要进入的子节点
            InsertRes ir = insert(next, uid, key);// 递归插入到子节点
            if(ir.newNode != 0) {// 子节点分裂了，需要把新的子节点挂到当前节点
                //是靠递归函数 insert() 自然返回值向上传播的
                //因为下面一层又分裂一次，导致上面一层节点多了一个键值对，所以要继续插入
                res = insertAndSplit(nodeUid, ir.newNode, ir.newKey);
            } else {
                res = new InsertRes();// 插入成功但没有发生分裂
            }
        }
        return res;
    }

    //实际插入 + 处理兄弟跳转 叶子结点中插入数据
    private InsertRes insertAndSplit(long nodeUid, long uid, long key) throws Exception {
        while(true) {
            Node node = Node.loadNode(this, nodeUid);
            InsertAndSplitRes iasr = node.insertAndSplit(uid, key);
            node.release();
            if(iasr.siblingUid != 0) {
                nodeUid = iasr.siblingUid;// 插入失败，去右兄弟继续插入
            } else {
                InsertRes res = new InsertRes();
                res.newNode = iasr.newSon;
                res.newKey = iasr.newKey;
                return res;
            }
        }
    }

    public void close() {
        bootDataItem.release();
    }
}
