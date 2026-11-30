package com.chatapp.user.component;

import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;
import com.chatapp.user.session.UserSession;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;

/** Renders one message bubble and keeps retry state visible to the user. */
public final class MessageCell extends ListCell<ChatMessageView> {

    private final Label bubble = new Label();
    private final HBox row = new HBox(bubble);
    private final long currentUserId;

    public MessageCell() {
        this(UserSession.instance().current().map(auth -> auth.userId()).orElse(0L));
    }

    public MessageCell(long currentUserId) {
        this.currentUserId = currentUserId;
        row.setSpacing(8);
        bubble.setWrapText(true);
        bubble.setMaxWidth(420);
        setText(null);
    }

    @Override
    protected void updateItem(ChatMessageView item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setGraphic(null);
            setText(null);
            return;
        }
        boolean outgoing = item.senderId() == currentUserId;
        bubble.setText(label(item, outgoing));
        bubble.getStyleClass().setAll(outgoing ? "chat-bubble-out" : "chat-bubble-in");
        bubble.setStyle(item.state() == DeliveryState.FAILED
            ? "-fx-border-color: #d32f2f; -fx-border-radius: 12;"
            : null);
        row.setAlignment(outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        setGraphic(row);
    }

    private static String label(ChatMessageView item, boolean outgoing) {
        return switch (item.state()) {
            case PENDING -> (outgoing ? "Bạn: " : "") + item.text() + "  •  đang gửi…";
            case FAILED -> (outgoing ? "Bạn: " : "") + item.text() + "  •  gửi lỗi, bấm để thử lại";
            case SENT -> (outgoing ? "Bạn: " : "") + item.text();
        };
    }
}
