package top.shijiayue.mydb.backend.dm.pageIndex;

public class PageInfo {
    public int pgno;//页号
    public int freeSpace;//剩余空间

    public PageInfo(int pgno, int freeSpace) {
        this.pgno = pgno;
        this.freeSpace = freeSpace;
    }
}
