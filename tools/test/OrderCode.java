// parity.test.mjs 도우미: Kotlin Db.orderCode() 와 같은 방식(java.util.regex, find() 후 1번 그룹)으로 주문번호를 읽는다.
// Kotlin Regex 는 java.util.regex 위에서 돌아가므로 같은 패턴·같은 호출이면 결과가 같다.
// 패턴은 Db.kt 에서 꺼낸 문자열을 받는다(여기에 복사해 두지 않음). 명령줄 인자는 환경에 따라 한글이 깨져서(ASCII) 표준 입력(UTF-8)으로 받는다.
// 사용: java tools/test/OrderCode.java  < 첫 줄 패턴, 이후 한 줄에 입력 하나  →  한 줄에 결과 하나("<null>" = 없음)
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;

public class OrderCode {
    public static void main(String[] a) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        Pattern p = Pattern.compile(in.readLine());
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
        String line;
        while ((line = in.readLine()) != null) {
            Matcher m = p.matcher(line);
            out.println(m.find() ? m.group(1) : "<null>");
        }
    }
}
