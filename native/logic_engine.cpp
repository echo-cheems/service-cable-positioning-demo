#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <ctime>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <sql.h>
#include <sqlext.h>
#endif

namespace {

struct Point {
    double lat;
    double lng;
};

std::string trim(const std::string& value) {
    std::string::size_type start = 0;
    while (start < value.size() && std::isspace(static_cast<unsigned char>(value[start])) != 0) {
        ++start;
    }
    std::string::size_type end = value.size();
    while (end > start && std::isspace(static_cast<unsigned char>(value[end - 1])) != 0) {
        --end;
    }
    return value.substr(start, end - start);
}

bool parse_double(const std::string& text, double& output) {
    char* end = nullptr;
    output = std::strtod(text.c_str(), &end);
    return end != nullptr && *end == '\0';
}

std::string escape_sql(const std::string& value) {
    std::string result;
    result.reserve(value.size());
    for (std::size_t i = 0; i < value.size(); ++i) {
        result.push_back(value[i]);
        if (value[i] == '\'') {
            result.push_back('\'');
        }
    }
    return result;
}

std::vector<std::string> split(const std::string& text, char delimiter) {
    std::vector<std::string> result;
    std::stringstream stream(text);
    std::string item;
    while (std::getline(stream, item, delimiter)) {
        result.push_back(item);
    }
    return result;
}

std::vector<Point> parse_points(const std::string& encoded) {
    std::vector<Point> points;
    std::stringstream stream(encoded);
    std::string pair;
    while (std::getline(stream, pair, ';')) {
        pair = trim(pair);
        if (pair.empty()) {
            continue;
        }
        std::string::size_type comma = pair.find(',');
        if (comma == std::string::npos) {
            continue;
        }
        double lat = 0.0;
        double lng = 0.0;
        if (!parse_double(trim(pair.substr(0, comma)), lat)) {
            continue;
        }
        if (!parse_double(trim(pair.substr(comma + 1)), lng)) {
            continue;
        }
        points.push_back(Point{lat, lng});
    }
    return points;
}

std::string encode_points(const std::vector<Point>& points) {
    std::ostringstream out;
    out << std::setprecision(15);
    for (std::size_t i = 0; i < points.size(); ++i) {
        if (i > 0) {
            out << ';';
        }
        out << points[i].lat << ',' << points[i].lng;
    }
    return out.str();
}

double line_distance(const Point& a, const Point& b) {
    const double dx = b.lat - a.lat;
    const double dy = b.lng - a.lng;
    return std::sqrt(dx * dx + dy * dy);
}

double polyline_length(const std::vector<Point>& points) {
    if (points.size() < 2) {
        return 0.0;
    }
    double total = 0.0;
    for (std::size_t i = 0; i + 1 < points.size(); ++i) {
        total += line_distance(points[i], points[i + 1]);
    }
    return total;
}

std::vector<Point> dedupe_polyline(const std::vector<Point>& points) {
    std::vector<Point> result;
    for (std::size_t i = 0; i < points.size(); ++i) {
        if (result.empty()
            || result.back().lat != points[i].lat
            || result.back().lng != points[i].lng) {
            result.push_back(points[i]);
        }
    }
    return result;
}

std::vector<Point> build_segment_polyline(const std::vector<Point>& points, const std::vector<Point>& tags) {
    if (!points.empty() && !tags.empty()) {
        std::vector<Point> result;
        result.push_back(points.front());
        for (std::size_t i = 0; i < tags.size(); ++i) {
            result.push_back(tags[i]);
        }
        result.push_back(points.back());
        return dedupe_polyline(result);
    }
    return dedupe_polyline(points);
}

bool parse_timestamp(const std::string& value, std::tm& output) {
    std::istringstream in(trim(value));
    in >> std::get_time(&output, "%Y-%m-%d %H:%M:%S");
    return !in.fail();
}

bool is_incoming_timestamp_newer(const std::string& incoming, const std::string& existing) {
    const std::string incoming_text = trim(incoming);
    const std::string existing_text = trim(existing);
    if (incoming_text.empty()) {
        return false;
    }
    if (existing_text.empty()) {
        return true;
    }
    std::tm incoming_tm = {};
    std::tm existing_tm = {};
    const bool incoming_ok = parse_timestamp(incoming_text, incoming_tm);
    const bool existing_ok = parse_timestamp(existing_text, existing_tm);
    if (incoming_ok && existing_ok) {
        return std::mktime(&incoming_tm) >= std::mktime(&existing_tm);
    }
    return incoming_text >= existing_text;
}

#ifdef _WIN32

std::string get_env(const char* key) {
    const char* value = std::getenv(key);
    return value == nullptr ? "" : std::string(value);
}

std::string get_env_or_default(const char* key, const char* fallback) {
    const std::string value = get_env(key);
    return value.empty() ? std::string(fallback) : value;
}

struct OdbcConnection {
    SQLHENV env;
    SQLHDBC dbc;
    OdbcConnection() : env(SQL_NULL_HENV), dbc(SQL_NULL_HDBC) {}
    ~OdbcConnection() {
        if (dbc != SQL_NULL_HDBC) {
            SQLDisconnect(dbc);
            SQLFreeHandle(SQL_HANDLE_DBC, dbc);
        }
        if (env != SQL_NULL_HENV) {
            SQLFreeHandle(SQL_HANDLE_ENV, env);
        }
    }
};

std::string extract_diag(SQLSMALLINT handle_type, SQLHANDLE handle) {
    std::ostringstream out;
    SQLCHAR state[7];
    SQLINTEGER native_error = 0;
    SQLCHAR message[512];
    SQLSMALLINT message_length = 0;
    SQLSMALLINT index = 1;
    while (SQLGetDiagRecA(handle_type, handle, index, state, &native_error, message, sizeof(message), &message_length) == SQL_SUCCESS) {
        if (index > 1) {
            out << " | ";
        }
        out << state << ":" << message;
        ++index;
    }
    return out.str();
}

bool parse_jdbc_dm_url(const std::string& url, std::string& host, std::string& port) {
    const std::string prefix = "jdbc:dm://";
    if (url.find(prefix) != 0) {
        return false;
    }
    std::string remainder = url.substr(prefix.size());
    std::string::size_type slash = remainder.find('/');
    if (slash != std::string::npos) {
        remainder = remainder.substr(0, slash);
    }
    std::string::size_type colon = remainder.find(':');
    if (colon == std::string::npos) {
        host = trim(remainder);
        port = "5236";
        return !host.empty();
    }
    host = trim(remainder.substr(0, colon));
    port = trim(remainder.substr(colon + 1));
    if (port.empty()) {
        port = "5236";
    }
    return !host.empty();
}

bool try_connect_string(SQLHDBC dbc, const std::string& connection_string) {
    SQLCHAR out_buffer[1024];
    SQLSMALLINT out_length = 0;
    SQLRETURN ret = SQLDriverConnectA(
        dbc,
        nullptr,
        reinterpret_cast<SQLCHAR*>(const_cast<char*>(connection_string.c_str())),
        SQL_NTS,
        out_buffer,
        sizeof(out_buffer),
        &out_length,
        SQL_DRIVER_NOPROMPT
    );
    return SQL_SUCCEEDED(ret);
}

bool connect_db(OdbcConnection& connection, std::string& error) {
    const std::string url = get_env_or_default("DM_NATIVE_DB_URL", "jdbc:dm://127.0.0.1:5236");
    const std::string username = get_env_or_default("DM_NATIVE_DB_USERNAME", "SYSDBA");
    const std::string password = get_env_or_default("DM_NATIVE_DB_PASSWORD", "PassiveIot2026");

    std::string host;
    std::string port;
    if (!parse_jdbc_dm_url(url, host, port)) {
        error = "invalid jdbc dm url";
        return false;
    }

    if (SQLAllocHandle(SQL_HANDLE_ENV, SQL_NULL_HANDLE, &connection.env) != SQL_SUCCESS) {
        error = "alloc env failed";
        return false;
    }
    if (SQLSetEnvAttr(connection.env, SQL_ATTR_ODBC_VERSION, reinterpret_cast<SQLPOINTER>(SQL_OV_ODBC3), 0) != SQL_SUCCESS) {
        error = "set odbc version failed";
        return false;
    }
    if (SQLAllocHandle(SQL_HANDLE_DBC, connection.env, &connection.dbc) != SQL_SUCCESS) {
        error = "alloc dbc failed";
        return false;
    }

    std::vector<std::string> connection_strings;
    connection_strings.push_back(
        "DRIVER={DM8 ODBC DRIVER};SERVER=" + host + ";TCP_PORT=" + port + ";UID=" + username + ";PWD=" + password + ";"
    );
    connection_strings.push_back(
        "DRIVER={DM8 ODBC DRIVER};SERVER=" + host + ":" + port + ";UID=" + username + ";PWD=" + password + ";"
    );
    connection_strings.push_back(
        "DRIVER={DM8 ODBC DRIVER};HOST=" + host + ";PORT=" + port + ";UID=" + username + ";PWD=" + password + ";"
    );

    for (std::size_t i = 0; i < connection_strings.size(); ++i) {
        if (try_connect_string(connection.dbc, connection_strings[i])) {
            return true;
        }
    }

    error = extract_diag(SQL_HANDLE_DBC, connection.dbc);
    return false;
}

bool execute_non_query(SQLHDBC dbc, const std::string& sql, std::string& error) {
    SQLHSTMT stmt = SQL_NULL_HSTMT;
    if (SQLAllocHandle(SQL_HANDLE_STMT, dbc, &stmt) != SQL_SUCCESS) {
        error = "alloc stmt failed";
        return false;
    }
    SQLRETURN ret = SQLExecDirectA(stmt, reinterpret_cast<SQLCHAR*>(const_cast<char*>(sql.c_str())), SQL_NTS);
    if (!SQL_SUCCEEDED(ret)) {
        error = extract_diag(SQL_HANDLE_STMT, stmt);
        SQLFreeHandle(SQL_HANDLE_STMT, stmt);
        return false;
    }
    SQLFreeHandle(SQL_HANDLE_STMT, stmt);
    return true;
}

bool execute_query(SQLHDBC dbc, const std::string& sql, std::vector<std::vector<std::string> >& rows, std::string& error) {
    SQLHSTMT stmt = SQL_NULL_HSTMT;
    if (SQLAllocHandle(SQL_HANDLE_STMT, dbc, &stmt) != SQL_SUCCESS) {
        error = "alloc stmt failed";
        return false;
    }
    SQLRETURN ret = SQLExecDirectA(stmt, reinterpret_cast<SQLCHAR*>(const_cast<char*>(sql.c_str())), SQL_NTS);
    if (!SQL_SUCCEEDED(ret)) {
        error = extract_diag(SQL_HANDLE_STMT, stmt);
        SQLFreeHandle(SQL_HANDLE_STMT, stmt);
        return false;
    }

    SQLSMALLINT column_count = 0;
    SQLNumResultCols(stmt, &column_count);
    while ((ret = SQLFetch(stmt)) != SQL_NO_DATA) {
        if (!SQL_SUCCEEDED(ret)) {
            error = extract_diag(SQL_HANDLE_STMT, stmt);
            SQLFreeHandle(SQL_HANDLE_STMT, stmt);
            return false;
        }
        std::vector<std::string> row;
        for (SQLUSMALLINT col = 1; col <= static_cast<SQLUSMALLINT>(column_count); ++col) {
            char buffer[1024];
            SQLLEN indicator = 0;
            SQLRETURN get_ret = SQLGetData(stmt, col, SQL_C_CHAR, buffer, sizeof(buffer), &indicator);
            if (indicator == SQL_NULL_DATA) {
                row.push_back("");
            } else if (SQL_SUCCEEDED(get_ret)) {
                row.push_back(std::string(buffer));
            } else {
                error = extract_diag(SQL_HANDLE_STMT, stmt);
                SQLFreeHandle(SQL_HANDLE_STMT, stmt);
                return false;
            }
        }
        rows.push_back(row);
    }
    SQLFreeHandle(SQL_HANDLE_STMT, stmt);
    return true;
}

std::string rows_to_tsv(const std::vector<std::vector<std::string> >& rows) {
    std::ostringstream out;
    for (std::size_t i = 0; i < rows.size(); ++i) {
        if (i > 0) {
            out << '\n';
        }
        for (std::size_t j = 0; j < rows[i].size(); ++j) {
            if (j > 0) {
                out << '\t';
            }
            out << rows[i][j];
        }
    }
    return out.str();
}

std::string read_stdin() {
    std::ostringstream out;
    out << std::cin.rdbuf();
    return out.str();
}

int db_select_all_epc() {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    if (!execute_query(
            connection.dbc,
            "SELECT SOURCE_NAME, SHEET_NAME, COLUMN_INDEX, CABLE_NAME, EPC_CODE, SORT_INDEX "
            "FROM CABLE_EPC_MAPPING ORDER BY CABLE_NAME, SHEET_NAME, COLUMN_INDEX, SORT_INDEX",
            rows,
            error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << rows_to_tsv(rows);
    return 0;
}

int db_find_sort_index(const std::string& cable_name, const std::string& epc_code) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    std::string sql =
        "SELECT SORT_INDEX FROM CABLE_EPC_MAPPING WHERE CABLE_NAME='"
        + escape_sql(cable_name)
        + "' AND EPC_CODE='"
        + escape_sql(epc_code)
        + "'";
    if (!execute_query(connection.dbc, sql, rows, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    if (!rows.empty() && !rows[0].empty()) {
        std::cout << rows[0][0];
    }
    return 0;
}

int db_replace_all_epc() {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    if (!execute_non_query(connection.dbc, "DELETE FROM CABLE_EPC_MAPPING", error)) {
        std::cerr << error << "\n";
        return 1;
    }
    const std::vector<std::string> lines = split(read_stdin(), '\n');
    for (std::size_t i = 0; i < lines.size(); ++i) {
        const std::string line = trim(lines[i]);
        if (line.empty()) {
            continue;
        }
        const std::vector<std::string> cols = split(line, '\t');
        if (cols.size() < 6) {
            continue;
        }
        std::string sql =
            "INSERT INTO CABLE_EPC_MAPPING "
            "(SOURCE_NAME, SHEET_NAME, COLUMN_INDEX, CABLE_NAME, EPC_CODE, SORT_INDEX, UPLOADED_AT) VALUES ('"
            + escape_sql(cols[0]) + "','"
            + escape_sql(cols[1]) + "',"
            + (cols[2].empty() ? "NULL" : cols[2]) + ",'"
            + escape_sql(cols[3]) + "','"
            + escape_sql(cols[4]) + "',"
            + (cols[5].empty() ? "NULL" : cols[5]) + ",CURRENT_TIMESTAMP)";
        if (!execute_non_query(connection.dbc, sql, error)) {
            std::cerr << error << "\n";
            return 1;
        }
    }
    std::cout << "OK";
    return 0;
}

int db_rename_epc_cable(const std::string& old_name, const std::string& new_name) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::string sql =
        "UPDATE CABLE_EPC_MAPPING SET CABLE_NAME='"
        + escape_sql(new_name)
        + "' WHERE CABLE_NAME='"
        + escape_sql(old_name)
        + "'";
    if (!execute_non_query(connection.dbc, sql, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << "OK";
    return 0;
}

int db_tag_has_data() {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    if (!execute_query(connection.dbc, "SELECT COUNT(*) FROM CABLE_TAG_POSITION", rows, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    const std::string value = rows.empty() || rows[0].empty() ? "0" : rows[0][0];
    long long count = std::atoll(value.c_str());
    std::cout << (count > 0 ? "1" : "0");
    return 0;
}

int db_select_all_tags() {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    if (!execute_query(
            connection.dbc,
            "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ "
            "FROM CABLE_TAG_POSITION ORDER BY CABLE_NAME, TAG_SEQ, ID",
            rows,
            error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << rows_to_tsv(rows);
    return 0;
}

int db_find_tag_by_id(const std::string& id) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    std::string sql =
        "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ "
        "FROM CABLE_TAG_POSITION WHERE ID=" + id;
    if (!execute_query(connection.dbc, sql, rows, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << rows_to_tsv(rows);
    return 0;
}

int db_find_tag_by_cable_epc(const std::string& cable_name, const std::string& epc_code) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    std::string sql =
        "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ "
        "FROM CABLE_TAG_POSITION WHERE CABLE_NAME='"
        + escape_sql(cable_name)
        + "' AND EPC_CODE='"
        + escape_sql(epc_code)
        + "'";
    if (!execute_query(connection.dbc, sql, rows, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << rows_to_tsv(rows);
    return 0;
}

int db_next_tag_id() {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::vector<std::vector<std::string> > rows;
    if (!execute_query(connection.dbc, "SELECT COALESCE(MAX(ID), 0) + 1 FROM CABLE_TAG_POSITION", rows, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    if (!rows.empty() && !rows[0].empty()) {
        std::cout << rows[0][0];
    }
    return 0;
}

int db_insert_tag(const std::vector<std::string>& args) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::string sql =
        "INSERT INTO CABLE_TAG_POSITION "
        "(ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT) VALUES ("
        + args[0] + ",'"
        + escape_sql(args[1]) + "','"
        + escape_sql(args[2]) + "','"
        + escape_sql(args[3]) + "',"
        + (args[4].empty() ? "NULL" : args[4]) + ","
        + args[5] + ","
        + args[6] + ",'"
        + escape_sql(args[7]) + "',CURRENT_TIMESTAMP)";
    if (!execute_non_query(connection.dbc, sql, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << "OK";
    return 0;
}

int db_rename_tag_cable(const std::string& old_name, const std::string& new_name) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::string sql =
        "UPDATE CABLE_TAG_POSITION SET CABLE_NAME='"
        + escape_sql(new_name)
        + "' WHERE CABLE_NAME='"
        + escape_sql(old_name)
        + "'";
    if (!execute_non_query(connection.dbc, sql, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << "OK";
    return 0;
}

int db_update_tag(const std::vector<std::string>& args) {
    OdbcConnection connection;
    std::string error;
    if (!connect_db(connection, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::string sql =
        "UPDATE CABLE_TAG_POSITION SET EPC_CODE='"
        + escape_sql(args[1])
        + "', TIME_READ='"
        + escape_sql(args[2])
        + "', LAT="
        + args[3]
        + ", LNG="
        + args[4]
        + ", TAG_SEQ="
        + (args[5].empty() ? "NULL" : args[5])
        + " WHERE ID="
        + args[0];
    if (!execute_non_query(connection.dbc, sql, error)) {
        std::cerr << error << "\n";
        return 1;
    }
    std::cout << "OK";
    return 0;
}

#endif

int run(int argc, char* argv[]) {
    if (argc < 2) {
        std::cerr << "missing command\n";
        return 1;
    }
    const std::string command = argv[1];
    if (command == "polyline-length") {
        if (argc < 3) {
            std::cerr << "missing points\n";
            return 1;
        }
        const std::vector<Point> points = parse_points(argv[2]);
        std::cout << std::setprecision(15) << polyline_length(points);
        return 0;
    }
    if (command == "segment-polyline") {
        if (argc < 4) {
            std::cerr << "missing points or tags\n";
            return 1;
        }
        const std::vector<Point> points = parse_points(argv[2]);
        const std::vector<Point> tags = parse_points(argv[3]);
        std::cout << encode_points(build_segment_polyline(points, tags));
        return 0;
    }
    if (command == "is-newer") {
        if (argc < 4) {
            std::cerr << "missing timestamps\n";
            return 1;
        }
        std::cout << (is_incoming_timestamp_newer(argv[2], argv[3]) ? '1' : '0');
        return 0;
    }

#ifdef _WIN32
    if (command == "epc-select-all") {
        return db_select_all_epc();
    }
    if (command == "epc-find-sort-index") {
        if (argc < 4) {
            std::cerr << "missing epc query args\n";
            return 1;
        }
        return db_find_sort_index(argv[2], argv[3]);
    }
    if (command == "epc-replace-all") {
        return db_replace_all_epc();
    }
    if (command == "epc-rename-cable") {
        if (argc < 4) {
            std::cerr << "missing rename args\n";
            return 1;
        }
        return db_rename_epc_cable(argv[2], argv[3]);
    }
    if (command == "tag-has-data") {
        return db_tag_has_data();
    }
    if (command == "tag-select-all") {
        return db_select_all_tags();
    }
    if (command == "tag-find-by-id") {
        if (argc < 3) {
            std::cerr << "missing tag id\n";
            return 1;
        }
        return db_find_tag_by_id(argv[2]);
    }
    if (command == "tag-find-by-cable-epc") {
        if (argc < 4) {
            std::cerr << "missing tag lookup args\n";
            return 1;
        }
        return db_find_tag_by_cable_epc(argv[2], argv[3]);
    }
    if (command == "tag-next-id") {
        return db_next_tag_id();
    }
    if (command == "tag-insert") {
        if (argc < 10) {
            std::cerr << "missing tag insert args\n";
            return 1;
        }
        std::vector<std::string> args;
        for (int i = 2; i < 10; ++i) {
            args.push_back(argv[i]);
        }
        return db_insert_tag(args);
    }
    if (command == "tag-rename-cable") {
        if (argc < 4) {
            std::cerr << "missing tag rename args\n";
            return 1;
        }
        return db_rename_tag_cable(argv[2], argv[3]);
    }
    if (command == "tag-update") {
        if (argc < 8) {
            std::cerr << "missing tag update args\n";
            return 1;
        }
        std::vector<std::string> args;
        for (int i = 2; i < 8; ++i) {
            args.push_back(argv[i]);
        }
        return db_update_tag(args);
    }
#endif

    std::cerr << "unknown command\n";
    return 1;
}

}  // namespace

int main(int argc, char* argv[]) {
    return run(argc, argv);
}
