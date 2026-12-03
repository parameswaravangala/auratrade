import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.springframework.security.crypto.bcrypt.BCrypt;

/** Reads a password on stdin and prints its BCrypt hash (cost 12). Run by hash-password.sh. */
public class HashPassword {
  public static void main(String[] args) throws Exception {
    String password =
        new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
    if (password == null || password.length() < 12) {
      System.err.println("The password must have at least 12 characters.");
      System.exit(1);
    }
    System.out.println(BCrypt.hashpw(password, BCrypt.gensalt(12)));
  }
}
