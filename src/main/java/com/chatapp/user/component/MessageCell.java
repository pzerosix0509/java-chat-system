package com.chatapp.user.component;

import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;
import com.chatapp.user.session.UserSession;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import java.util.function.Function;

/** Renders one message bubble and keeps retry state visible to the user. */
public final class MessageCell extends ListCell<ChatMessageView> {

    private final Label bubble = new Label();
    private final Label sender = new Label();
    private final VBox content = new VBox(3, sender, bubble);
    private final HBox row = new HBox(content);
    private final long currentUserId;
    private final Function<ChatMessageView, String> senderLabel;

    public MessageCell() {
        this(UserSession.instance().current().map(auth -> auth.userId()).orElse(0L));
    }

    public MessageCell(long currentUserId) {
        this(currentUserId, message -> "");
    }

    public MessageCell(long currentUserId, Function<ChatMessageView, String> senderLabel) {
        this.currentUserId = currentUserId;
        this.senderLabel = senderLabel;
        row.setSpacing(8);
        sender.getStyleClass().add("chat-sender");
        sender.managedProperty().bind(sender.visibleProperty());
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
        String name = senderLabel.apply(item);
        sender.setText(name);
        sender.setVisible(!name.isBlank());
        bubble.setText(label(item));
        bubble.getStyleClass().setAll(outgoing ? "chat-bubble-out" : "chat-bubble-in");
        bubble.setStyle(item.state() == DeliveryState.FAILED
            ? "-fx-border-color: #d32f2f; -fx-border-radius: 12;"
            : null);
        row.setAlignment(outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        content.setAlignment(outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        setGraphic(row);
    }

    private static String label(ChatMessageView item) {
        return switch (item.state()) {
            case PENDING -> item.text() + "  •  đang gửi…";
            case FAILED -> item.text() + "  •  gửi lỗi, bấm để thử lại";
            case SENT -> item.text();
        };
    }
}
