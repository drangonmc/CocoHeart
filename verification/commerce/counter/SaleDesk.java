package cn.hotcoco.cocoheart.verify.market;

import cn.hotcoco.cocoheart.trade.TradeMailbox;
import java.sql.SQLException;
import java.util.UUID;
import org.bukkit.entity.Player;

/** 只给本次隔离试验的领取插件公开查询能力。不给数据库、连接或关库权限。 */
public interface SaleDesk {
    record Ticket(UUID order, UUID buyer, long price, TradeMailbox.Request request) {}
    Ticket begin(Player actor);
    boolean paid(Ticket ticket) throws SQLException;
    void finishTrial();
}
