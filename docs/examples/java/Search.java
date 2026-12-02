package demo;

import java.sql.Connection;
import java.sql.Statement;
import javax.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
public class Search {

    private Connection db;

    @GetMapping("/search")
    public void search(HttpServletRequest request) throws Exception {
        String term = request.getParameter("q");
        String where = " WHERE name LIKE '" + term + "'";
        Statement stmt = db.createStatement();
        stmt.execute("SELECT * FROM products" + where);
    }
}
