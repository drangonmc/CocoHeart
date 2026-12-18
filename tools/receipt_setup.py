"""独立试验组件的显式建库工具。只接受全新目录，拒绝复用旧文件或遗留的数据库日志。"""
import argparse
from pathlib import Path
import sqlite3


def initialize(folder, schema):
    if folder.is_symlink() or (folder.exists() and any(folder.iterdir())):
        raise FileExistsError("需要全新目录。已有配置、数据或日志时请检查原库，不能另建空库。")
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / "receipts.sqlite"
    path.touch(exist_ok=False)
    db = sqlite3.connect(path.resolve().as_uri() + "?mode=rw", uri=True)
    try:
        db.execute(schema.read_text("utf8"))
        db.commit()
    finally:
        db.close()
    return path


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--init", type=Path, required=True, help="新的试验服插件数据目录")
    args = parser.parse_args()
    schema = Path(__file__).resolve().with_name("schema.sql")
    if not schema.is_file():
        schema = Path(__file__).resolve().parents[1] / "extensions/receipts/src/main/resources/schema.sql"
    print(initialize(args.init, schema))
