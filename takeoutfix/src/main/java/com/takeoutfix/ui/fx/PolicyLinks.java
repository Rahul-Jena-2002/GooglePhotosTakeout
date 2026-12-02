package com.takeoutfix.ui.fx;

import com.takeoutfix.shared.util.BrowserUtil;
import javafx.scene.control.Alert;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.stage.Window;

final class PolicyLinks {
    static final String PRIVACY_URL = "https://takeoutfix.pages.dev/privacy";
    static final String TERMS_URL = "https://takeoutfix.pages.dev/terms";

    private PolicyLinks() {}

    static FlowPane create() {
        var privacy = createLink("Privacy Policy", PRIVACY_URL);
        var terms = createLink("Terms of Service", TERMS_URL);
        return new FlowPane(8, 4, privacy, terms);
    }

    static void open(String url, Window owner) {
        if (BrowserUtil.openBrowser(url)) return;
        var alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle("Open in browser");
        alert.setHeaderText("TakeoutFix could not open your browser.");
        var address = new TextField(url);
        address.setEditable(false);
        address.setAccessibleText("Policy address");
        address.setPrefColumnCount(url.length());
        alert.getDialogPane().setContent(address);
        if (owner != null) {
            alert.initOwner(owner);
            if (owner.getScene() != null) {
                alert.getDialogPane().getStylesheets().setAll(owner.getScene().getStylesheets());
            }
        }
        alert.show();
        address.requestFocus();
        address.selectAll();
    }

    private static Hyperlink createLink(String label, String url) {
        var link = new Hyperlink(label);
        link.setStyle("-fx-text-fill: -color-accent-emphasis;");
        link.setOnAction(event -> open(url, link.getScene() == null ? null : link.getScene().getWindow()));
        return link;
    }
}
