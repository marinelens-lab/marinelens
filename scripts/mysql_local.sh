#!/usr/bin/env bash
set -euo pipefail
# This host's user-space MySQL; never changes a system MySQL installation.
runtime_dir=${MARINE_RUNTIME:-$HOME/marinelens-runtime}
mysql_dir=${MYSQL_HOME:-$runtime_dir/tools/mysql-8.4.13-linux-glibc2.28-x86_64-minimal}
export LD_LIBRARY_PATH="$runtime_dir/tools/mysql-libs/usr/lib/x86_64-linux-gnu:${LD_LIBRARY_PATH:-}"
exec "$mysql_dir/bin/mysqld" --no-defaults --basedir="$mysql_dir" --datadir="$runtime_dir/mysql-data" --socket="$runtime_dir/mysql.sock" --port=3307 --bind-address=127.0.0.1 --mysqlx=0 --log-error="$runtime_dir/mysql.log" --pid-file="$runtime_dir/mysql.pid" --innodb-buffer-pool-size=128M
