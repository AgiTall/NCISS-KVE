package kz.nciskve.controller;

import kz.nciskve.exception.ApiException;
import kz.nciskve.service.AuthService;
import kz.nciskve.service.DatabaseService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import static kz.nciskve.service.DatabaseService.str;

@RestController
@RequestMapping("/api/search")
public class SearchController {

    private static final Set<String> SCOPES = Set.of("all", "applications", "customers", "executors", "documents", "remarks");

    private final DatabaseService db;
    private final AuthService auth;

    public SearchController(DatabaseService db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    @GetMapping
    public Map<String, Object> globalSearch(
            @RequestParam(value = "q", defaultValue = "") String q,
            @RequestParam(value = "scope", defaultValue = "all") String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "entity_type", required = false) String entityType,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "token", required = false) String queryToken
    ) {
        Map<String, Object> user = auth.getCurrentUser(authHeader, queryToken);
        if (!SCOPES.contains(scope)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Некорректный scope поиска");
        }

        String query = q.trim();
        String like = "%" + query + "%";
        AuthService.TenantFilter tf = auth.buildTenantFilter(user, "a");

        return db.inTransaction(conn -> {
            List<Map<String, Object>> applications = List.of();
            List<Map<String, Object>> customers = List.of();
            List<Map<String, Object>> executors = List.of();
            List<Map<String, Object>> documents = List.of();
            List<Map<String, Object>> remarks = List.of();

            if ("all".equals(scope) || "applications".equals(scope)) {
                List<String> conds = new ArrayList<>();
                List<Object> params = new ArrayList<>(tf.params());
                conds.add(tf.sql());
                if (!query.isEmpty()) {
                    conds.add("(a.application_number LIKE ? OR a.title LIKE ? OR a.object_address LIKE ? "
                            + "OR a.designer_name LIKE ? OR a.designer_bin LIKE ? OR a.description LIKE ? "
                            + "OR c.name LIKE ? OR e.name LIKE ?)");
                    for (int i = 0; i < 8; i++) params.add(like);
                }
                if (status != null && !status.isBlank() && !"all".equals(status)) {
                    conds.add("a.status = ?");
                    params.add(status);
                }
                applications = db.queryListParams(
                        conn,
                        """
                        SELECT a.id, a.application_number, a.title, a.object_address, a.region,
                               a.status, a.contract_amount, a.created_at,
                               c.name AS customer_name, c.iin_bin AS customer_iin_bin,
                               e.name AS executor_name
                        FROM applications a
                        JOIN customers c ON c.id = a.customer_id
                        JOIN executors e ON e.id = a.executor_id
                        WHERE %s
                        ORDER BY a.id DESC
                        LIMIT 50
                        """.formatted(String.join(" AND ", conds)),
                        params
                );
            }

            if ("all".equals(scope) || "customers".equals(scope)) {
                List<String> conds = new ArrayList<>();
                List<Object> params = new ArrayList<>();
                conds.add("1=1");
                if ("customer".equals(str(user.get("role"))) && user.get("customer_id") != null) {
                    conds.add("c.id = ?");
                    params.add(user.get("customer_id"));
                }
                if ("individual".equals(entityType) || "legal".equals(entityType)) {
                    conds.add("c.entity_type = ?");
                    params.add(entityType);
                }
                if (!query.isEmpty()) {
                    conds.add("(c.name LIKE ? OR c.iin_bin LIKE ? OR c.director_name LIKE ? OR c.region LIKE ? OR c.email LIKE ? OR c.phone LIKE ?)");
                    for (int i = 0; i < 6; i++) params.add(like);
                }
                customers = db.queryListParams(
                        conn,
                        """
                        SELECT c.id, c.entity_type, c.name, c.iin_bin, c.region, c.phone, c.email,
                               (SELECT COUNT(*) FROM applications a WHERE a.customer_id = c.id) AS applications_count
                        FROM customers c
                        WHERE %s
                        ORDER BY c.id DESC
                        LIMIT 30
                        """.formatted(String.join(" AND ", conds)),
                        params
                );
            }

            if ("all".equals(scope) || "executors".equals(scope)) {
                List<String> conds = new ArrayList<>();
                List<Object> params = new ArrayList<>();
                conds.add("1=1");
                if (!query.isEmpty()) {
                    conds.add("(e.name LIKE ? OR e.bin LIKE ? OR e.accreditation_no LIKE ? OR e.specializations LIKE ? OR e.director_name LIKE ? OR e.region LIKE ?)");
                    for (int i = 0; i < 6; i++) params.add(like);
                }
                executors = db.queryListParams(
                        conn,
                        """
                        SELECT e.id, e.name, e.bin, e.accreditation_no, e.specializations, e.region, e.status, e.rating
                        FROM executors e
                        WHERE %s
                        ORDER BY e.id ASC
                        LIMIT 30
                        """.formatted(String.join(" AND ", conds)),
                        params
                );
            }

            if ("all".equals(scope) || "documents".equals(scope)) {
                List<String> condsUp = new ArrayList<>();
                List<Object> paramsUp = new ArrayList<>(tf.params());
                condsUp.add(tf.sql());
                if (!query.isEmpty()) {
                    condsUp.add("(d.original_filename LIKE ? OR d.doc_type_name LIKE ? OR d.sha256_hash LIKE ? OR a.application_number LIKE ?)");
                    for (int i = 0; i < 4; i++) paramsUp.add(like);
                }
                List<Map<String, Object>> upRows = db.queryListParams(
                        conn,
                        """
                        SELECT d.id, 'uploaded' AS source, d.application_id, a.application_number,
                               d.doc_type_name AS title, d.original_filename AS subtitle,
                               d.version, d.sha256_hash, d.created_at
                        FROM application_documents d
                        JOIN applications a ON a.id = d.application_id
                        WHERE %s
                        ORDER BY d.id DESC
                        LIMIT 25
                        """.formatted(String.join(" AND ", condsUp)),
                        paramsUp
                );

                List<String> condsGen = new ArrayList<>();
                List<Object> paramsGen = new ArrayList<>(tf.params());
                condsGen.add(tf.sql());
                if (!query.isEmpty()) {
                    condsGen.add("(g.doc_number LIKE ? OR g.title LIKE ? OR g.rendered_text LIKE ? OR g.sha256_hash LIKE ? OR a.application_number LIKE ?)");
                    for (int i = 0; i < 5; i++) paramsGen.add(like);
                }
                List<Map<String, Object>> genRows = db.queryListParams(
                        conn,
                        """
                        SELECT g.id, 'generated' AS source, g.application_id, a.application_number,
                               g.title, g.doc_number AS subtitle, g.doc_kind, g.status,
                               g.version, g.sha256_hash, g.created_at
                        FROM generated_documents g
                        JOIN applications a ON a.id = g.application_id
                        WHERE %s
                        ORDER BY g.id DESC
                        LIMIT 25
                        """.formatted(String.join(" AND ", condsGen)),
                        paramsGen
                );
                List<Map<String, Object>> combined = new ArrayList<>(genRows);
                combined.addAll(upRows);
                documents = combined;
            }

            if ("all".equals(scope) || "remarks".equals(scope)) {
                List<String> conds = new ArrayList<>();
                List<Object> params = new ArrayList<>(tf.params());
                conds.add(tf.sql());
                if (!query.isEmpty()) {
                    conds.add("(r.summary LIKE ? OR r.normative_basis LIKE ? OR r.section_name LIKE ? OR a.application_number LIKE ?)");
                    for (int i = 0; i < 4; i++) params.add(like);
                }
                remarks = db.queryListParams(
                        conn,
                        """
                        SELECT r.id, r.application_id, a.application_number, r.section_name,
                               r.category, r.normative_basis, r.summary, r.status, r.due_date, r.author_name
                        FROM remarks r
                        JOIN applications a ON a.id = r.application_id
                        WHERE %s
                        ORDER BY r.id DESC
                        LIMIT 30
                        """.formatted(String.join(" AND ", conds)),
                        params
                );
            }

            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("applications", applications.size());
            counts.put("customers", customers.size());
            counts.put("executors", executors.size());
            counts.put("documents", documents.size());
            counts.put("remarks", remarks.size());
            int total = counts.values().stream().mapToInt(Integer::intValue).sum();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("query", query);
            out.put("applications", applications);
            out.put("customers", customers);
            out.put("executors", executors);
            out.put("documents", documents);
            out.put("remarks", remarks);
            out.put("counts", counts);
            out.put("total", total);
            return out;
        });
    }
}
