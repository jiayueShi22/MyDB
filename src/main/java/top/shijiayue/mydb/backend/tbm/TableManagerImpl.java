package top.guoziyang.mydb.backend.tbm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import top.guoziyang.mydb.backend.dm.DataManager;
import top.guoziyang.mydb.backend.parser.statement.Begin;
import top.guoziyang.mydb.backend.parser.statement.Create;
import top.guoziyang.mydb.backend.parser.statement.Delete;
import top.guoziyang.mydb.backend.parser.statement.Insert;
import top.guoziyang.mydb.backend.parser.statement.Select;
import top.guoziyang.mydb.backend.parser.statement.Update;
import top.guoziyang.mydb.backend.utils.Parser;
import top.guoziyang.mydb.backend.vm.VersionManager;
import top.guoziyang.mydb.common.Error;

public class TableManagerImpl implements TableManager {
    VersionManager vm;// 版本管理器，负责事务和数据版本控制
    DataManager dm; // 数据管理器，负责底层数据存储和访问
    private Booter booter;  // 管理启动时的表头 UID
    private Map<String, Table> tableCache;// 表名 → 表对象(结构)（已提交的）
    private Map<Long, List<Table>> xidTableCache; // 事务编号 → 表对象（未提交的）  “某个事务（用 xid 表示）在它自己还没提交时，临时新建了哪些表
 //提交后才会从这里“转正”到 tableCache 回滚时则彻底舍弃，不对其他事务暴露
    private Lock lock; // 保证并发线程安全
    
    TableManagerImpl(VersionManager vm, DataManager dm, Booter booter) {
        this.vm = vm;
        this.dm = dm;
        this.booter = booter;
        this.tableCache = new HashMap<>();
        this.xidTableCache = new HashMap<>();
        lock = new ReentrantLock();
        loadTables();//通过 loadTables() 从 Booter 记录的 UID 链表中恢复表结构（用于数据库重启时恢复）
    }

    //通过头表 UID，不断加载链表中的表，并缓存到 tableCache，实现数据库的持久化表结构恢复。
    private void loadTables() {
        long uid = firstTableUid();
        while(uid != 0) {
            Table tb = Table.loadTable(this, uid);
            uid = tb.nextUid;
            tableCache.put(tb.name, tb);
        }
    }

    //从 Booter 中读取 当前链表的头节点 UID（即最新创建的表）
    private long firstTableUid() {
        byte[] raw = booter.load();
        return Parser.parseLong(raw);
    }
//从 Booter 中更新当前链表的头节点 UID（即最新创建的表）
    private void updateFirstTableUid(long uid) {
        byte[] raw = Parser.long2Byte(uid);
        booter.update(raw);
    }




    //场景： 客户端开始一次 SQL 事务，比如 BEGIN;
    //public class Begin {
    //    public boolean isRepeatableRead;
    //}
    @Override
    public BeginRes begin(Begin begin) {//开启一个事务（前端发起的操作第一步）
        //根据是否 RepeatableRead 创建不同隔离级别事务
        BeginRes res = new BeginRes();
        int level = begin.isRepeatableRead?1:0;//调用 vm.begin(...) 获取事务编号 xid
        res.xid = vm.begin(level);
        res.result = "begin".getBytes();
        return res;//返回结果给客户端
    }
    //调用 VM 提交事务，通知完成，修改数据成为“可见版本”
    //场景： 客户端发来 COMMIT; 指令时
    @Override
    public byte[] commit(long xid) throws Exception {
        vm.commit(xid);
        return "commit".getBytes();
    }
    @Override
    public byte[] abort(long xid) {
        vm.abort(xid);
        return "abort".getBytes();
    }

    //显示当前数据库中所有表的结构
    //遍历 tableCache（已提交表）
    //加上 xidTableCache（当前事务中新建还没提交的表）
    //拼接成字符串返回
    //场景： SQL 中的 SHOW TABLES; 或调试用
    //只是返回了 表的结构信息（元信息），例如：
    //表名 字段名 字段类型（int32, string 等） 是否有索引
    //Table: user
    //(id, int32, Index)
    //(name, string, NoIndex)
    @Override
    public byte[] show(long xid) {
        lock.lock();
        try {
            StringBuilder sb = new StringBuilder();
            for (Table tb : tableCache.values()) {
                sb.append(tb.toString()).append("\n");
            }
            List<Table> t = xidTableCache.get(xid);
            if(t == null) {
                return "\n".getBytes();
            }
            for (Table tb : t) {
                sb.append(tb.toString()).append("\n");
            }
            return sb.toString().getBytes();
        } finally {
            lock.unlock();
        }
    }

    //创建一张新表
    //更新表头 把新建表放入tableCache xidTableCache
    //不管这个表有没有被提交，在磁盘中这个表结构已经在了，
    //即使表结构还没有“事务提交”，它依然会被放入 tableCache 中，是为了保证 表结构的一致性 ——
    // 只要头表 UID 被更新了，就必须保证新建表能被找回，因此必须立即放入缓存，不然就丢了。
    @Override
    public byte[] create(long xid, Create create) throws Exception {
        lock.lock();//加锁，确保多线程安全
        try {
            if(tableCache.containsKey(create.tableName)) {
                throw Error.DuplicatedTableException;//检查重名
            }
            Table table = Table.createTable(this, firstTableUid(), xid, create);//调用 Table.createTable() 创建表结构
            updateFirstTableUid(table.uid);//更新头表 UID（头插法）
            tableCache.put(create.tableName, table);//“头插法”需要保证链表完整 将该表放入缓存中（提交表 + 当前事务的表列表）
            if(!xidTableCache.containsKey(xid)) {
                xidTableCache.put(xid, new ArrayList<>());
            }
            xidTableCache.get(xid).add(table);
            return ("create " + create.tableName).getBytes();
        } finally {
            lock.unlock();
        }
    }

    //向指定表插入数据
    //场景： SQL：INSERT INTO xxx VALUES (...)
    @Override
    public byte[] insert(long xid, Insert insert) throws Exception {
        lock.lock();
        Table table = tableCache.get(insert.tableName);//读取缓存中的表结构
        lock.unlock();
        if(table == null) {
            throw Error.TableNotFoundException;
        }
        table.insert(xid, insert);//调用表的 insert() 方法进行插入（含索引维护）
        return "insert".getBytes();
    }
    //场景： SQL：SELECT ... FROM xxx WHERE ...
    @Override
    public byte[] read(long xid, Select read) throws Exception {
        lock.lock();
        Table table = tableCache.get(read.tableName);
        lock.unlock();
        if(table == null) {
            throw Error.TableNotFoundException;
        }
        return table.read(xid, read).getBytes();
    }

    // SQL：UPDATE xxx SET ... WHERE ...
    @Override
    public byte[] update(long xid, Update update) throws Exception {
        lock.lock();
        Table table = tableCache.get(update.tableName);
        lock.unlock();
        if(table == null) {
            throw Error.TableNotFoundException;
        }
        int count = table.update(xid, update);
        return ("update " + count).getBytes();
    }

    //SQL：DELETE FROM xxx WHERE ...
    @Override
    public byte[] delete(long xid, Delete delete) throws Exception {
        lock.lock();
        Table table = tableCache.get(delete.tableName);
        lock.unlock();
        if(table == null) {
            throw Error.TableNotFoundException;
        }
        int count = table.delete(xid, delete);
        return ("delete " + count).getBytes();
    }
}
