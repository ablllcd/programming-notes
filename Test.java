import java.util.HashMap;

public class Test {
    public static void main(String[] args) {
        System.out.println(climb(3));
    }

    public static int climb(int n){
        int p,q,r;
        p = 1;
        q = 2;
        r= 0;
        for (int i = 3; i <= n; i++) {
            r = p + q;
            p=q; q=r;
        }

        return r;
    }
}