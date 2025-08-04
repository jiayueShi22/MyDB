package top.guoziyang.mydb.backend.im;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import top.guoziyang.mydb.backend.common.SubArray;
import top.guoziyang.mydb.backend.dm.dataItem.DataItem;
import top.guoziyang.mydb.backend.tm.TransactionManagerImpl;
import top.guoziyang.mydb.backend.utils.Parser;

/**
 * Node结构如下：
 * [LeafFlag][KeyNumber][SiblingUid]
 * SiblingUid右兄弟节点在磁盘上的 UID（唯一标识符）。
 *    1          2         8
 * [Son0][Key0][Son1][Key1]...[SonN][KeyN]
 */
public class Node {
    static final int IS_LEAF_OFFSET = 0;//表示是否是叶子节点；
    static final int NO_KEYS_OFFSET = IS_LEAF_OFFSET+1;//key 的个数（short 类型，占 2 字节）；
    static final int SIBLING_OFFSET = NO_KEYS_OFFSET+2;//兄弟节点 UID（long，占 8 字节）；
    static final int NODE_HEADER_SIZE = SIBLING_OFFSET+8;//header 总长度 = 11 字节（1+2+8）；

    static final int BALANCE_NUMBER = 32;//一个节点最多可以容纳 64 个 key
    //分裂之后，每个新节点会持有 BALANCE_NUMBER（即 32）个 key。
    static final int NODE_SIZE = NODE_HEADER_SIZE + (2*8)*(BALANCE_NUMBER*2+2);
    //在 MyDB 中，地址和 key 都用 long（8 字节）表示
// +2 插入腾位冗余 = 1 对； 哨兵 key = 1 对；
    //Node 类持有了其 B+ 树结构的引用，DataItem 的引用和 SubArray 的引用，用于方便快速修改数据和释放数据。
    BPlusTree tree;//当前 Node 所属的 B+ 树；
    DataItem dataItem;//底层对应磁盘页的数据项对象；
    SubArray raw;//实际字节数组的封装（用于读写）；//一个 B+ 树节点在磁盘上的完整内容 —— 也就是你看到的结构：
//[LeafFlag][KeyNumber][SiblingUid][Son0][Key0][Son1][Key1]...[SonN][KeyN]
    long uid;//当前节点对应的 UID（页号）。

    //设置是否为叶子节点；
    static void setRawIsLeaf(SubArray raw, boolean isLeaf) {
        if(isLeaf) {
            raw.raw[raw.start + IS_LEAF_OFFSET] = (byte)1;//设置是否为叶子节点； 是叶子节点 → 1，否则 → 0；
        } else {
            raw.raw[raw.start + IS_LEAF_OFFSET] = (byte)0;
        }
    }
    //获取是否为叶子节点；
    static boolean getRawIfLeaf(SubArray raw) {
        return raw.raw[raw.start + IS_LEAF_OFFSET] == (byte)1;
    }

    static void setRawNoKeys(SubArray raw, int noKeys) {//写入 key 数量（short，占 2 字节）；
        System.arraycopy(Parser.short2Byte((short)noKeys), 0, raw.raw, raw.start+NO_KEYS_OFFSET, 2);
    }
    static int getRawNoKeys(SubArray raw) {//读取 key 数量；
        return (int)Parser.parseShort(Arrays.copyOfRange(raw.raw, raw.start+NO_KEYS_OFFSET, raw.start+NO_KEYS_OFFSET+2));
    }

    //设置兄弟节点 UID（用于叶子节点之间顺序遍历）；
    static void setRawSibling(SubArray raw, long sibling) {
        System.arraycopy(Parser.long2Byte(sibling), 0, raw.raw, raw.start+SIBLING_OFFSET, 8);
    }
    static long getRawSibling(SubArray raw) {
        return Parser.parseLong(Arrays.copyOfRange(raw.raw, raw.start+SIBLING_OFFSET, raw.start+SIBLING_OFFSET+8));
    }

    //存第 k 个 Son 的位置 存入son对应的值。
    static void setRawKthSon(SubArray raw, long uid, int kth) {
        int offset = raw.start+NODE_HEADER_SIZE+kth*(8*2);//从当前节点的原始字节数组 raw.raw 中，定位到第 kth 个 Son 的起始位置。
        System.arraycopy(Parser.long2Byte(uid), 0, raw.raw, offset, 8);
    }
    static long getRawKthSon(SubArray raw, int kth) {
        int offset = raw.start+NODE_HEADER_SIZE+kth*(8*2);
        return Parser.parseLong(Arrays.copyOfRange(raw.raw, offset, offset+8));
    }

    //存第 k 个 key 的位置 存入key对应的值。
    static void setRawKthKey(SubArray raw, long key, int kth) {
        int offset = raw.start+NODE_HEADER_SIZE+kth*(8*2)+8;
        System.arraycopy(Parser.long2Byte(key), 0, raw.raw, offset, 8);
    }
    static long getRawKthKey(SubArray raw, int kth) {
        int offset = raw.start+NODE_HEADER_SIZE+kth*(8*2)+8;
        return Parser.parseLong(Arrays.copyOfRange(raw.raw, offset, offset+8));
    }


    //将原始 raw  from中从第 kth 个 (Son, Key) 起的数据，复制到另一个 raw  to的起始位置；
    //用于节点 split。
    static void copyRawFromKth(SubArray from, SubArray to, int kth) {
        int offset = from.start+NODE_HEADER_SIZE+kth*(8*2);
        System.arraycopy(from.raw, offset, to.raw, to.start+NODE_HEADER_SIZE, from.end-offset);
    }

    //从第 k+1 个 (Son, Key) 起，把后面的数据往后挪一格（16 字节）；
    //用于插入时腾位置。
    static void shiftRawKth(SubArray raw, int kth) {
        int begin = raw.start+NODE_HEADER_SIZE+(kth+1)*(8*2);//你准备在第 kth 个位置插入一个新的 (Son, Key) 对；
       // 为此你需要将从第 kth+1 对开始的所有 (Son, Key) 对 往后移动 1 个位置（16 字节）；
        int end = raw.start+NODE_SIZE-1;//整个 raw.raw 的最后一个字节偏移；是你能操作的最后一字节位置。
        for(int i = end; i >= begin; i --) {
            raw.raw[i] = raw.raw[i-(8*2)];//[Son0][Key0] [SonX][KeyX] [Son1][Key1][Son2][Key2]   这个里面是不是先挪动son2键值对，再挪动1
        }
    }

    //生成一个根节点的数据
    static byte[] newRootRaw(long left, long right, long key)  {//left 和 right 就是两个子节点的 UID
        SubArray raw = new SubArray(new byte[NODE_SIZE], 0, NODE_SIZE);//它将存放整个 Node 的结构信息；

        setRawIsLeaf(raw, false);
        setRawNoKeys(raw, 2);//第一个是你传入的 key 第二个是 Long.MAX_VALUE（哨兵 key）
        setRawSibling(raw, 0);
        setRawKthSon(raw, left, 0);//设置第 0 对 (Son, Key)：
        setRawKthKey(raw, key, 0);
        setRawKthSon(raw, right, 1);//设置第 1 对 (Son, Key)：
        setRawKthKey(raw, Long.MAX_VALUE, 1);

        return raw.raw;
    }

    //创建一个空的“叶子节点”。
    //这个函数通常用于 新建索引文件的时候，也就是：
    //“我要开始建立一棵新的 B+ 树，但还没有任何数据”—— 那就从一个空的叶子节点开始！
    static byte[] newNilRootRaw(){
        SubArray raw = new SubArray(new byte[NODE_SIZE], 0, NODE_SIZE);

        setRawIsLeaf(raw, true);//说明这个节点是最底层的节点，将来可以存放 (key, uid) 记录对；
        setRawNoKeys(raw, 0);
        setRawSibling(raw, 0);

        return raw.raw;
    }
//从磁盘中读取某个 UID 对应的 索引节点（B+树中的一个节点），然后包装成 Node 类，供程序后续操作（查找、插入、分裂等）。
    static Node loadNode(BPlusTree bTree, long uid) throws Exception {
        DataItem di = bTree.dm.read(uid);//通过 BPlusTree 内部的 DM（DataManager） 组件，从磁盘中 读取 UID 对应的数据项；有效 长度 数据
        assert di != null;//安全保护机制：保证磁盘上真的存在对应的节点。
        Node n = new Node();//创建一个新的 Node 对象 n，表示即将构造的索引节点。
        n.tree = bTree;
        n.dataItem = di;
        n.raw = di.data();//di里面的数据=raw.raw
        n.uid = uid;
        return n;
    }

    public void release() {
        dataItem.release();
    }

    public boolean isLeaf() {
        dataItem.rLock();
        try {
            return getRawIfLeaf(raw);
        } finally {
            dataItem.rUnLock();
        }
    }

//在一个非叶子节点中查找：给定 key 应该沿着哪条子树分支（即哪个子节点）继续往下走。用于确定“下一跳”去哪个节点继续查找。
    class SearchNextRes {
        long uid;// 下一跳应该走向的子节点 UID
        long siblingUid; // 如果没找到，可能要跳去兄弟节点
    }

    //给定一个待查找的 key，在当前节点中决定下一步要走哪一个子节点。
    public SearchNextRes searchNext(long key) {
        dataItem.rLock();
        try {
            SearchNextRes res = new SearchNextRes();
            int noKeys = getRawNoKeys(raw);//获取当前节点中的 key 数量（可能是 1~64 个）。
            //遍历每一个 key；
            //一旦发现 key < ik，就说明应该走第 i 个子节点；
            //设置 res.uid = getRawKthSon(raw, i) 表示下一跳；
            //直接返回。
            for(int i = 0; i < noKeys; i ++) {
                long ik = getRawKthKey(raw, i);
                if(key < ik) {
                    res.uid = getRawKthSon(raw, i);
                    res.siblingUid = 0;
                    return res;
                }
            }
            res.uid = 0;
            res.siblingUid = getRawSibling(raw);//你要找的 key 更大，应该往右边兄弟节点跳转；
            return res;

        } finally {
            dataItem.rUnLock();
        }
    }

    //B+ 树叶子节点的范围查找（区间查询）逻辑
    //✅ 给定 [leftKey, rightKey]，在当前叶子节点中，找到所有在这个范围内的记录 UID，
    // 并且，如果查到节点末尾还没查完，就返回兄弟节点 UID 以便继续。
    class LeafSearchRangeRes {
        List<Long> uids;
        long siblingUid;
    }

    public LeafSearchRangeRes leafSearchRange(long leftKey, long rightKey) {
        dataItem.rLock();
        try {
            int noKeys = getRawNoKeys(raw);
            int kth = 0;
            while(kth < noKeys) {//从头开始遍历每个 key（第 kth 个）；
                long ik = getRawKthKey(raw, kth);
                //一旦发现某个 key ≥ leftKey，就说明查找区间从这里开始；
               // kth 记录起点下标。
                if(ik >= leftKey) {
                    break;
                }
                kth ++;
            }
            //✅ 第二步：收集 key ≤ rightKey 的所有数据 UID
            List<Long> uids = new ArrayList<>();
            while(kth < noKeys) {
                long ik = getRawKthKey(raw, kth);
                if(ik <= rightKey) {
                    uids.add(getRawKthSon(raw, kth));
                    kth ++;
                } else {
                    break;
                }
            }
            //🔁 第三步：查到末尾，是否需要跳兄弟节点？
            long siblingUid = 0;
            //如果你查到了最后一个 key（说明当前页已经“用完了”）；
            //但你查的 rightKey 还可能命中下一个兄弟节点的内容；
            //那就把当前节点的 [SiblingUid] 字段返回；
            //由上层逻辑决定是否继续读取兄弟节点接着查。
            if(kth == noKeys) {
                siblingUid = getRawSibling(raw);
            }
            LeafSearchRangeRes res = new LeafSearchRangeRes();
            res.uids = uids;
            res.siblingUid = siblingUid;
            return res;
        } finally {
            dataItem.rUnLock();
        }
    }

    //在当前节点中插入一条 (key, uid) 对，
    // 如果插入后超出容量，就进行分裂，并返回新节点信息，以便父节点做更新。
    class InsertAndSplitRes {
        long siblingUid, newSon, newKey;
        //siblingUid: 如果插入失败（比如 key 不该插入当前节点），告诉外层应该跳到兄弟节点；
        //newSon: 如果插入成功并发生了分裂，新创建出来的右节点 UID；
        //newKey: 分裂后返回的“新 key”，会插入父节点。
    }

    //插入并判断是否需要分裂
    public InsertAndSplitRes insertAndSplit(long uid, long key) throws Exception {
        boolean success = false;//success 标记是否插入成功；
        Exception err = null;
        InsertAndSplitRes res = new InsertAndSplitRes();

        dataItem.before();//开启写前日志（before）
        try {
            success = insert(uid, key);//尝试插入 (key, uid)。
            if(!success) {
                res.siblingUid = getRawSibling(raw);
                return res;//当前节点无法插入该 key（通常是 key 太大，该走兄弟节点）；
            }
            if(needSplit()) {//如果需要分裂：
                try {
                    SplitRes r = split();//调用 split()，将本节点一分为二；
                    res.newSon = r.newSon;
                    res.newKey = r.newKey;
                    return res;
                } catch(Exception e) {
                    err = e;
                    throw e;
                }
            } else {
                return res;//返回一个空的结构体，不包含 newSon 和 newKey，表示当前节点插入完就够了。
            }
        } finally {
            if(err == null && success) {
                //如果没有异常、并且插入成功：
                //调用 after() 正式提交对页的修改；
                dataItem.after(TransactionManagerImpl.SUPER_XID);
                //索引管理器（IM 模块）操作的数据结构是“系统级元数据”，它们不是用户级事务能独立控制的对象，
                //它代表一个不参与回滚和隔离检查的系统级操作。
            } else {
                dataItem.unBefore();//调用 unBefore() 回滚之前做的临时修改（相当于撤销对内存的更改）。
            }
        }
    }

    //向当前节点插入一个 [key → uid] 键值对
    private boolean insert(long uid, long key) {
        int noKeys = getRawNoKeys(raw);
        int kth = 0;
        //这一段是：找到第一个“key ≥ 待插入 key”的位置 kth；
        //kth 是你要插入的位置；
        while(kth < noKeys) {
            long ik = getRawKthKey(raw, kth);
            if(ik < key) {
                kth ++;
            } else {
                break;
            }
        }
        //如果你要插在节点最后面（kth == noKeys）；
        //并且还有兄弟节点（siblingUid != 0）；
        //那说明：这个 key 应该插入到右兄弟那里，不归这个节点管；
        //返回 false，让外层逻辑去找兄弟节点继续插入。
        if(kth == noKeys && getRawSibling(raw) != 0) return false;

        //1️⃣ 当前节点是叶子节点
        if(getRawIfLeaf(raw)) {
            shiftRawKth(raw, kth);//把第 kth 及以后的 [Son,Key] 对右移一位，腾出空位；
            setRawKthKey(raw, key, kth);
            setRawKthSon(raw, uid, kth);
            setRawNoKeys(raw, noKeys+1);
        } else {//2️⃣ 当前节点是非叶子节点
            //新的 key 配对的是原来的 Son（即之前被新 key 替代的位置），
            //新的 Son 配对的是原来的 key（它向后挪一位）
            long kk = getRawKthKey(raw, kth);//把原本位置 kth 的 key（kk）保存下来；
            setRawKthKey(raw, key, kth);
            shiftRawKth(raw, kth+1);//然后右移第 kth+1 之后的部分；
            setRawKthKey(raw, kk, kth+1);//把原 kth 的 key 插入 kth+1；
            setRawKthSon(raw, uid, kth+1);//把新的 son（uid）插在 kth+1；
            setRawNoKeys(raw, noKeys+1);//更新 key 数量。
        }
        return true;
    }

    private boolean needSplit() {
        return BALANCE_NUMBER*2 == getRawNoKeys(raw);
    }

    class SplitRes {
        long newSon, newKey;
        //newSon：新建右半节点的 UID；
        //newKey：这个 key 是分裂点的第一个 key，要告诉父节点；
    }

    private SplitRes split() throws Exception {
        //创建一个新的字节数组，用来构建新节点的数据结构；
        SubArray nodeRaw = new SubArray(new byte[NODE_SIZE], 0, NODE_SIZE);
        setRawIsLeaf(nodeRaw, getRawIfLeaf(raw));//新建的节点和原节点类型相同（是叶子就叶子，是非叶子就非叶子）；
        setRawNoKeys(nodeRaw, BALANCE_NUMBER);//设置新节点的 key 数为一半（32 个）；
        setRawSibling(nodeRaw, getRawSibling(raw));//新建节点的兄弟节点，继承原节点的兄弟指针；
        //即“我分裂出来的新节点的右边是谁 = 我原来右边是谁”。
        copyRawFromKth(raw, nodeRaw, BALANCE_NUMBER);//从原节点的第 32 个 key 开始，把后半部分的 [Son][Key] 内容复制到新节点；
        //将新节点写入磁盘，拿到它的 UID（son）；
        long son = tree.dm.insert(TransactionManagerImpl.SUPER_XID, nodeRaw.raw);
        setRawNoKeys(raw, BALANCE_NUMBER);//原节点只保留前半部分 key；
        //即使磁盘或内存上还残留了老数据，只要 KeyNumber = 32，后半部分也不会被读取！
        setRawSibling(raw, son);//原节点的 sibling 指向新节点；

        SplitRes res = new SplitRes();
        res.newSon = son;
        res.newKey = getRawKthKey(nodeRaw, 0);//newKey 是新节点的第一个 key（用于让父节点插入）；
        return res;
    }

    //调试和打印 Node 节点信息
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();//构造一个字符串拼接器 sb，用于组装打印内容。
        sb.append("Is leaf: ").append(getRawIfLeaf(raw)).append("\n");
        int KeyNumber = getRawNoKeys(raw);
        sb.append("KeyNumber: ").append(KeyNumber).append("\n");
        sb.append("sibling: ").append(getRawSibling(raw)).append("\n");
        for(int i = 0; i < KeyNumber; i ++) {//遍历每一个 (Son, Key) 对；
            sb.append("son: ").append(getRawKthSon(raw, i)).append(", key: ").append(getRawKthKey(raw, i)).append("\n");
        }
        return sb.toString();
    }

}
