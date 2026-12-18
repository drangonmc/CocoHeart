package cn.hotcoco.cocoheart.data;

import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** 试用接口。只记录已发生的业务事实，不代替交易簿扣款或发货。 */
public interface ReceiptService {
    enum Space { PRIVATE, SHARED }
    enum Result { ADDED, REPEATED, CONFLICT }
    record Receipt(UUID actor, long amount) {
        public Receipt {
            if (actor == null || amount <= 0) throw new IllegalArgumentException("Invalid receipt");
        }
    }

    interface Book {
        // 只允许由插件在后台调用。遇到异常先按原编号核对，不自动重做业务。
        Result record(UUID request, Receipt value) throws SQLException;
        Optional<Receipt> find(UUID request) throws SQLException;

        // 一旦停止，不再接收新操作。在途数据库连接释放后，此通知才完成。
        CompletionStage<Void> stopped();
    }

    /** 由 JavaPlugin 所属类直接申请，本次启用有效。 */
    Book open(Space space);
}
