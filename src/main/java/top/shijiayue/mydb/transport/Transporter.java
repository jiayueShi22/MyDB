package top.guoziyang.mydb.transport;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;

import org.apache.commons.codec.DecoderException;
import org.apache.commons.codec.binary.Hex;

public class Transporter {
    private Socket socket;
    private BufferedReader reader;
    private BufferedWriter writer;

    public Transporter(Socket socket) throws IOException {
        this.socket = socket;
        this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));//负责接收数据，一次读一行（readLine）
        this.writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream()));//负责发送数据，一次写一行（write + flush）
    }

    //发送数据
    public void send(byte[] data) throws Exception {
        String raw = hexEncode(data);// 把字节数组转为十六进制字符串
        writer.write(raw); // 写入 socket 输出流
        writer.flush(); // 强制立即发送
    }
//接收数据
    public byte[] receive() throws Exception {
        String line = reader.readLine(); // 读取一整行字符串
        if(line == null) {
            close();
        }
        return hexDecode(line);// 把十六进制字符串还原成 byte[]
    }

    public void close() throws IOException {
        writer.close();
        reader.close();
        socket.close();
    }

    private String hexEncode(byte[] buf) {// 把字节数组转为十六进制字符串
        return Hex.encodeHexString(buf, true)+"\n";// 转换后自动加换行
    }
    // 把十六进制字符串还原成 byte[]
    private byte[] hexDecode(String buf) throws DecoderException {
        return Hex.decodeHex(buf);
    }
}
