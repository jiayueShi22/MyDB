package top.shijiayue.mydb.backend.dm.logger;

import java.io.File;

import org.junit.Test;
//这段测试完整验证：
//✅ 日志能正确写入并持久化到磁盘；
//✅ 日志文件关闭后还能重新打开并恢复；
//✅ 读取日志内容时，顺序和数据都和写入时完全一致；
//✅ 最后能安全删除日志文件。
public class LoggerTest {
    @Test
    public void testLogger() {
        Logger lg = Logger.create("D:\\java_project\\MYDB-master\\tmp\\logger_test");
        lg.log("aaa".getBytes());
        lg.log("bbb".getBytes());
        lg.log("ccc".getBytes());
        lg.log("ddd".getBytes());
        lg.log("eee".getBytes());
        lg.close();

        lg = Logger.open("D:\\java_project\\MYDB-master\\tmp\\logger_test");
        lg.rewind();

        byte[] log = lg.next();
        assert log != null;
        assert "aaa".equals(new String(log));

        log = lg.next();
        assert log != null;
        assert "bbb".equals(new String(log));

        log = lg.next();
        assert log != null;
        assert "ccc".equals(new String(log));

        log = lg.next();
        assert log != null;
        assert "ddd".equals(new String(log));

        log = lg.next();
        assert log != null;
        assert "eee".equals(new String(log));

        log = lg.next();
        assert log == null;

        lg.close();

        assert new File("D:\\java_project\\MYDB-master\\tmp\\logger_test.log").delete();
    }
}
