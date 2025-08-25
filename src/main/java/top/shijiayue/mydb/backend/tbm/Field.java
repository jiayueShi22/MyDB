package top.shijiayue.mydb.backend.tbm;

import java.util.Arrays;
import java.util.List;

import com.google.common.primitives.Bytes;

import top.shijiayue.mydb.backend.im.BPlusTree;
import top.shijiayue.mydb.backend.parser.statement.SingleExpression;
import top.shijiayue.mydb.backend.tm.TransactionManagerImpl;
import top.shijiayue.mydb.backend.utils.Panic;
import top.shijiayue.mydb.backend.utils.ParseStringRes;
import top.shijiayue.mydb.backend.utils.Parser;
import top.shijiayue.mydb.common.Error;

/**
 * field 表示字段信息
 * 二进制格式为：
 * [FieldName][TypeName][IndexUid]
 * 如果field无索引，IndexUid为0
 */
public class Field {
    long uid;
    private Table tb;
    String fieldName;
    String fieldType;
    private long index;
    private BPlusTree bt;



    //load Field和parseSelf()方法 :
    // 从 VM 中读取一个字段结构的二进制信息，然后解析成一个 Field 对象，
    // 得到字段名、字段类型、是否建了索引（如果有就加载索引树）。

    // 给定某个字段信息在 VM 中的 UID，
    // 以及它所属的表对象 tb，把这个字段的内容读出来，封装成一个 Field 对象返回。
    public static Field loadField(Table tb, long uid) {
        byte[] raw = null;
        try {
            raw = ((TableManagerImpl)tb.tbm).vm.read(TransactionManagerImpl.SUPER_XID, uid);
       //raw = [DATA]
            //tb.tbm----这张表是由哪个 TableManager 管的？
        } catch (Exception e) {
            Panic.panic(e);
        }
        assert raw != null;
        //创建一个 Field 对象，表示这个字段
        //把刚读到的原始数据交给 parseSelf() 方法，去从中提取出字段名、字段类型、索引信息等
        return new Field(uid, tb).parseSelf(raw);
    }

    public Field(long uid, Table tb) {
        this.uid = uid;
        this.tb = tb;
    }

    public Field(Table tb, String fieldName, String fieldType, long index) {
        this.tb = tb;
        this.fieldName = fieldName;
        this.fieldType = fieldType;
        this.index = index;
    }

    //把从 VM 中读出来的 byte[] 解析为字段名、字段类型、索引 UID，并封装进当前 Field 对象中。
    private Field parseSelf(byte[] raw) {
        int position = 0;
        ParseStringRes res = Parser.parseString(raw);//调用 Parser.parseString 解析第一个字符串字段（格式是 [长度][内容]）
        fieldName = res.str;
        position += res.next;//res.next 是用了多少字节（包括长度字节和内容）
        res = Parser.parseString(Arrays.copyOfRange(raw, position, raw.length));
        fieldType = res.str;//得到字段类型，比如 "int32"、"string" 等
        position += res.next;//再次更新位置
        this.index = Parser.parseLong(Arrays.copyOfRange(raw, position, position+8));
       //如果字段建了索引，这里就是索引的 B+ 树根节点 UID；否则为 0
        if(index != 0) {
            try {
                bt = BPlusTree.load(index, ((TableManagerImpl)tb.tbm).dm);
            } catch(Exception e) {
                Panic.panic(e);
            }
        }
        return this;//返回当前 Field 对象
    }

    // 创建字段 Field 对象，并将其持久化存入 VM 的工厂方法
    public static Field createField(Table tb, long xid, String fieldName, String fieldType, boolean indexed) throws Exception {
        typeCheck(fieldType);//检查字段类型是否合法（必须是 "int32", "int64", "string" 之一）
        Field f = new Field(tb, fieldName, fieldType, 0);//创建一个 Field 对象，字段的索引 UID 暂时为 0（还没建索引）
        if(indexed) {
            //调用 BPlusTree.create(...) 创建一个 B+ 树，得到根节点 UID
            long index = BPlusTree.create(((TableManagerImpl)tb.tbm).dm);
            //加载这个 B+ 树
            BPlusTree bt = BPlusTree.load(index, ((TableManagerImpl)tb.tbm).dm);
            f.index = index;
            f.bt = bt;
        }
        //将这个字段结构 序列化成 byte[]，通过 vm.insert(...) 写入 VM 系统
        //它是事务的一部分，使用当前事务编号 xid
        f.persistSelf(xid);
        return f;//返回这个完成初始化 + 持久化的字段对象
    }

    private void persistSelf(long xid) throws Exception {
        byte[] nameRaw = Parser.string2Byte(fieldName);
        byte[] typeRaw = Parser.string2Byte(fieldType);
        byte[] indexRaw = Parser.long2Byte(index);
        this.uid = ((TableManagerImpl)tb.tbm).vm.insert(xid, Bytes.concat(nameRaw, typeRaw, indexRaw));
    //把 nameRaw + typeRaw + indexRaw 三部分拼接成完整字段结构 [FieldName][TypeName][IndexUid]
        //然后调用 VM 的 insert() 方法写入版本管理系统，记录这个结构，返回 UID
        //这就等于把这个字段持久化进了数据库底层结构里！
    }
//检查字段类型是否合法（必须是 "int32", "int64", "string" 之一）
    private static void typeCheck(String fieldType) throws Exception {
        if(!"int32".equals(fieldType) && !"int64".equals(fieldType) && !"string".equals(fieldType)) {
            throw Error.InvalidFieldException;
        }
    }

    public boolean isIndexed() {
        return index != 0;
    }

    //把某条记录插入这个字段的 B+ 树索引中，建立 “字段值 → 数据 UID” 的索引映射。
    //这个函数就是“把某字段的值（如 id=1001）和该行的唯一编号（uid=8888）插入到索引 B+ 树中”，
    // 让后续能通过字段值快速找到数据。
    public void insert(Object key, long uid) throws Exception {
        //uid：这条完整记录在 数据管理器（DM） 中的地址（定位整个行数据）
        //因为 B+ 树只能存 long 类型的键
        //所以不同字段类型（string、int）都要统一转换成 long
        long uKey = value2Uid(key);
        bt.insert(uKey, uid);
    }

    //在字段的索引（B+ 树）中执行范围查询
    //返回值是符合条件的数据 UID 列表
    public List<Long> search(long left, long right) throws Exception {
        return bt.searchRange(left, right);
    }

    //把 SQL 中的字符串值转换成对应的 Java 类型值。
//"123" → 123（int 或 long）
//""Tom"" → "Tom"
//👉 用于：从 SQL 表达式中提取出“值”的时候使用。
    public Object string2Value(String str) {
        switch(fieldType) {
            case "int32":
                return Integer.parseInt(str);
            case "int64":
                return Long.parseLong(str);
            case "string":
                return str;
        }
        return null;
    }

    //把字段的值（Object 类型）转换成一个 long 类型的数字，用作 B+ 树索引键（key）使用。
    public long value2Uid(Object key) {
        long uid = 0;
        switch(fieldType) {
            case "string":
                uid = Parser.str2Uid((String)key);//用某种方法转换成一个 long（通常是 hash 或编码方式）
                break;
            case "int32":
                int uint = (int)key;
                return (long)uint;
            case "int64":
                uid = (long)key;
                break;
        }
        return uid;
    }

    //将字段值根据其类型（int32 / int64 / string）转换成对应的二进制字节数组
    public byte[] value2Raw(Object v) {
        byte[] raw = null;
        switch(fieldType) {
            case "int32":
                raw = Parser.int2Byte((int)v);
                break;
            case "int64":
                raw = Parser.long2Byte((long)v);
                break;
            case "string":
                raw = Parser.string2Byte((String)v);
                break;
        }
        return raw;
    }

    class ParseValueRes {
        Object v; // v 是解析出来的字段值（可能是 int、long 或 String）
        int shift;  // shift 是这个字段值在字节数组中占用的长度（字节数）
    }

//根据字段类型，从 raw 字节数组中提取出一个字段的值，并告诉你这个值用了多少字节。
    public ParseValueRes parserValue(byte[] raw) {
        ParseValueRes res = new ParseValueRes();
        switch(fieldType) {
            case "int32":
                res.v = Parser.parseInt(Arrays.copyOf(raw, 4));
                res.shift = 4;
                break;
            case "int64":
                res.v = Parser.parseLong(Arrays.copyOf(raw, 8));
                res.shift = 8;
                break;
            case "string":
                ParseStringRes r = Parser.parseString(raw);
                res.v = r.str;
                res.shift = r.next;
                break;
        }
        return res;
    }

    //把字段值转换为字符串（用于输出或打印）
    //👉 用于：打印查询结果或调试。
    public String printValue(Object v) {
        String str = null;
        switch(fieldType) {
            case "int32":
                str = String.valueOf((int)v);
                break;
            case "int64":
                str = String.valueOf((long)v);
                break;
            case "string":
                str = (String)v;
                break;
        }
        return str;
    }

    //输出字段信息，如：
    //(id, int32, Index)
    @Override
    public String toString() {
        return new StringBuilder("(")
            .append(fieldName)
            .append(", ")
            .append(fieldType)
            .append(index!=0?", Index":", NoIndex")
            .append(")")
            .toString();
    }

    //把一个 where 表达式（如 id > 5）转化成一个搜索区间 [left, right]
    //SingleExpression 表示 WHERE 子句中的单个比较条件
    //例如：
    //id > 5
    public FieldCalRes calExp(SingleExpression exp) throws Exception {
        Object v = null;
        FieldCalRes res = new FieldCalRes();
        switch(exp.compareOp) {
            case "<":
                res.left = 0;
                v = string2Value(exp.value);
                res.right = value2Uid(v);
                if(res.right > 0) {
                    res.right --;
                }
                break;
            case "=":
                v = string2Value(exp.value);
                res.left = value2Uid(v);
                res.right = res.left;
                break;
            case ">":
                res.right = Long.MAX_VALUE;
                v = string2Value(exp.value);
                res.left = value2Uid(v) + 1;
                break;
        }
        return res;
    }
}
