"""独立试验组件的显式建库工具。只接受全新目录，拒绝复用旧文件或遗留的数据库日志。"""
import argparse
import os
import tempfile
from pathlib import Path
import sqlite3


def initialize(folder, schema):
    if folder.is_symlink() or (folder.exists() and any(folder.iterdir())):
        raise FileExistsError("需要全新目录。已有配置、数据或日志时请检查原库，不能另建空库。")
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / "receipts.sqlite"
    # 临时库和正式库在同一分区。建表失败只移除本次临时目录，不认领或覆盖已有文件。
    with tempfile.TemporaryDirectory(prefix=".new-receipts-", dir=folder) as work:
        temporary = Path(work) / "new.sqlite"
        db = sqlite3.connect(temporary)
        try:
            db.execute(schema.read_text("utf8"))
            columns = [tuple(row[1:4]) + (row[5],) for row in db.execute("PRAGMA table_info(cocoheart_receipts)")]
            expected = [("space_id", "VARBINARY(128)", 1, 1), ("request_id", "CHAR(36)", 1, 2),
                        ("actor", "CHAR(36)", 1, 0), ("amount", "BIGINT", 1, 0)]
            if columns != expected or db.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
                raise ValueError("账本结构或完整性检查失败")
            db.commit()
        finally:
            db.close()
        os.link(temporary, path)
    return path


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--init", type=Path, required=True, help="新的试验服插件数据目录")
    args = parser.parse_args()
    schema = Path(__file__).resolve().with_name("schema.sql")
    if not schema.is_file():
        schema = Path(__file__).resolve().parents[1] / "extensions/receipts/src/main/resources/schema.sql"
    print(initialize(args.init, schema))
