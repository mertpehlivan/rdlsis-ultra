package net.rdlultra.shared.crypto;

/**
 * A database column holding values sealed with {@link MasterKey} (O6 KEK rotation): each module declares its own as a
 * bean; the rotation re-seals every value under the sealing key and counts them per purpose. All parts are trusted
 * constants written into SQL (never request input).
 *
 * @param table         table name
 * @param idColumn      primary key column (keyset pagination)
 * @param column        the sealed bytea column
 * @param purposeSql    SQL expression giving the sealing purpose of a row, e.g. {@code 'mfa-secret'} or
 *                      {@code 'app-setting-' || section}
 * @param shreddedWhere condition of rows whose value was destroyed on purpose (crypto-shredding), or null
 */
public record SealedColumn(String table, String idColumn, String column, String purposeSql, String shreddedWhere) {
}
