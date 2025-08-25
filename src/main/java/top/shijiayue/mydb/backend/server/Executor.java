package top.shijiayue.mydb.backend.server;

import top.shijiayue.mydb.backend.parser.Parser;
import top.shijiayue.mydb.backend.parser.statement.Abort;
import top.shijiayue.mydb.backend.parser.statement.Begin;
import top.shijiayue.mydb.backend.parser.statement.Commit;
import top.shijiayue.mydb.backend.parser.statement.Create;
import top.shijiayue.mydb.backend.parser.statement.Delete;
import top.shijiayue.mydb.backend.parser.statement.Insert;
import top.shijiayue.mydb.backend.parser.statement.Select;
import top.shijiayue.mydb.backend.parser.statement.Show;
import top.shijiayue.mydb.backend.parser.statement.Update;
import top.shijiayue.mydb.backend.tbm.BeginRes;
import top.shijiayue.mydb.backend.tbm.TableManager;
import top.shijiayue.mydb.common.Error;

//SQL 执行引擎，它的职责是：
//处理一条 SQL 语句（字节形式）
//自动管理事务（begin、commit、abort）
//调用 TBM 去执行具体逻辑（增删查改）
public class Executor {
    private long xid;
    TableManager tbm;

    public Executor(TableManager tbm) {
        this.tbm = tbm;
        this.xid = 0;  // 初始化还未开启事务
    }

    public void close() {
        if(xid != 0) {
            System.out.println("Abnormal Abort: " + xid);
            tbm.abort(xid);
        }
    }

    //处理用户主动开启/提交/回滚事务的情况。
    public byte[] execute(byte[] sql) throws Exception {
        System.out.println("Execute: " + new String(sql));
        Object stat = Parser.Parse(sql);//调用 SQL 解析器，把字节形式的 SQL 变成结构化对象（比如 Select、Insert）。
        //用 instanceof 判断 SQL 类型，然后分派给 TBM
        if(Begin.class.isInstance(stat)) {
            if(xid != 0) {
                throw Error.NestedTransactionException;
            }
            BeginRes r = tbm.begin((Begin)stat);
            xid = r.xid;
            return r.result;
        } else if(Commit.class.isInstance(stat)) {
            if(xid == 0) {
                throw Error.NoTransactionException;
            }
            byte[] res = tbm.commit(xid);
            xid = 0;
            return res;
        } else if(Abort.class.isInstance(stat)) {
            if(xid == 0) {
                throw Error.NoTransactionException;
            }
            byte[] res = tbm.abort(xid);
            xid = 0;//当前已经不处于任何事务中了。
            //当前这个客户端执行线程（即 Executor 实例）
            //已经处理完一个事务
            //为了防止误用、嵌套等问题，将内存变量 xid 清零
            //表示这个线程当前没有“活跃事务”了
            //它不会影响之前发生过的“磁盘上的记录”。
            return res;
        } else {//非事务语句交给 execute2() 去处理
            return execute2(stat);// Select, Insert 等等
        }
    }

    //处理增删查改等非事务语句
    private byte[] execute2(Object stat) throws Exception {
        boolean tmpTransaction = false;
        Exception e = null;
        if(xid == 0) {
            tmpTransaction = true;
            BeginRes r = tbm.begin(new Begin());
            xid = r.xid;
        }
        try {
            byte[] res = null;
            if(Show.class.isInstance(stat)) {
                res = tbm.show(xid);
            } else if(Create.class.isInstance(stat)) {
                res = tbm.create(xid, (Create)stat);
            } else if(Select.class.isInstance(stat)) {
                res = tbm.read(xid, (Select)stat);
            } else if(Insert.class.isInstance(stat)) {
                res = tbm.insert(xid, (Insert)stat);
            } else if(Delete.class.isInstance(stat)) {
                res = tbm.delete(xid, (Delete)stat);
            } else if(Update.class.isInstance(stat)) {
                res = tbm.update(xid, (Update)stat);
            }
            return res;
        } catch(Exception e1) {
            e = e1;
            throw e;
        } finally {
            if(tmpTransaction) {
                if(e != null) {
                    tbm.abort(xid);
                } else {
                    tbm.commit(xid);
                }
                xid = 0;
            }
        }
    }
}
