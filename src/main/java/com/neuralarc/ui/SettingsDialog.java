package com.neuralarc.ui;

import com.neuralarc.model.AiRecommendationSettings;
import com.neuralarc.model.PortfolioEmailSettings;
import com.neuralarc.model.BrokerType;
import com.neuralarc.model.ApplicationMode;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.service.AppSettingsService;
import com.neuralarc.util.AppMetadata;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.ThemeColors;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

public class SettingsDialog extends JDialog {
    private static final Path APP_DATA_DIR = AppMetadata.appDataDirectory();
    private static final int OUTER_PADDING = 16;
    private static final int SECTION_GAP = 12;
    private static final int FIELD_GAP = 10;
    private static final int SECTION_INNER_PADDING = 10;
    private static final int FORM_LABEL_COLUMN_WIDTH = 210;
    private static final int FORM_VALUE_COLUMN_WIDTH = 320;
    private static final Color DIALOG_BG = UIManager.getColor("Panel.background") != null
            ? UIManager.getColor("Panel.background")
            : Color.WHITE;
    private static final Color INPUT_BG = UIManager.getColor("TextField.background") != null
            ? UIManager.getColor("TextField.background")
            : Color.WHITE;
    private static final Color INPUT_BORDER = ThemeColors.color("NeuralArc.Input.border", new Color(190, 190, 200));
    private static final Color INPUT_DISABLED_BG = new Color(240, 242, 246);
    private static final Color INPUT_DISABLED_BORDER = ThemeColors.color("NeuralArc.Input.border", new Color(214, 218, 225));
    private static final Color INPUT_DISABLED_TEXT = new Color(142, 148, 160);
    private static final Color TEXT_PRIMARY = UIManager.getColor("Label.foreground") != null
            ? UIManager.getColor("Label.foreground")
            : new Color(45, 45, 50);
    private static final Color TEXT_MUTED = UIManager.getColor("Label.disabledForeground") != null
            ? UIManager.getColor("Label.disabledForeground")
            : new Color(130, 130, 130);

    private final JTextField emailField = new JTextField(25);
    private final JTextField apiKeyField = new JTextField(25);
    private final JPasswordField apiSecretField = new JPasswordField(25);
    private final JLabel applicationModeLabel = new JLabel("Application mode:");
    private final JLabel apiKeyLabel = new JLabel("API key:");
    private final JLabel apiSecretLabel = new JLabel("API secret:");
    private final JTextField endpointField = new JTextField(AppMetadata.analyticsEndpointDefault(), 25);
    private final JCheckBox telemetryEnabled = new JCheckBox("Send daily diagnostic logs", true);
    private final JCheckBox verboseApiJsonLogging = new JCheckBox("Pretty-print broker API JSON in logs", AppSettingsService.DEFAULT_VERBOSE_API_JSON_LOGGING);
    private final JCheckBox autoPausePollingWhenMarketClosed = new JCheckBox("Auto pause polling when market is closed", AppSettingsService.DEFAULT_AUTO_PAUSE_POLLING_WHEN_MARKET_CLOSED);
    private final JCheckBox extendedHoursTradingEnabled = new JCheckBox("Enable extended-hours trading", AppSettingsService.DEFAULT_EXTENDED_HOURS_TRADING_ENABLED);
    private final JCheckBox allowDuplicateSymbolStrategies = new JCheckBox("Allow the same symbol in different workspaces", AppSettingsService.DEFAULT_ALLOW_DUPLICATE_SYMBOL_STRATEGIES);
    private final JTextField defaultStrategyPollingSecondsField = new JTextField(String.valueOf(AppSettingsService.DEFAULT_STRATEGY_POLLING_SECONDS), 25);
    private final JCheckBox defaultRepeatCycleAfterProfitExitEnabled = new JCheckBox(
            "Repeat cycle after profitable exit",
            AppSettingsService.DEFAULT_REPEAT_CYCLE_AFTER_PROFIT_EXIT_ENABLED
    );
    private final JCheckBox defaultResubmitOnExpiryEnabled = new JCheckBox(
            "Resubmit strategy on expiry",
            AppSettingsService.DEFAULT_RESUBMIT_ON_EXPIRY_ENABLED
    );
    private final JComboBox<TimeInForce> manualBuyTimeInForceBox = new JComboBox<>(TimeInForce.values());
    // Every email preference lives in the Communication section; the trade alert boxes are its own.
    private final CommunicationSettingsPanel communicationSettingsPanel = new CommunicationSettingsPanel();
    private final JCheckBox emailOnBuyExpected = communicationSettingsPanel.buyExpectedCheckBox();
    private final JCheckBox emailOnSellExecuted = communicationSettingsPanel.sellExecutedCheckBox();
    private final JCheckBox saveCredentials = new JCheckBox("Save credentials locally", false);
    private final JButton verifyConnectionButton = new JButton("Verify Connection");
    private final JButton exportStrategiesButton = new JButton("Export Strategies");
    private final JButton importStrategiesButton = new JButton("Import Strategies");
    private final JLabel connectionStatus = new JLabel("Connection not verified");
    private final JComboBox<BrokerType> brokerBox = new JComboBox<>(BrokerType.values());
    private final JComboBox<ApplicationMode> appModeBox = new JComboBox<>(ApplicationMode.values());
    private final AiRecommendationSettingsPanel aiRecommendationSettingsPanel = new AiRecommendationSettingsPanel();
    private final AgentSettingsPanel agentSettingsPanel = new AgentSettingsPanel();
    private final ScannerEntrySettingsPanel scannerEntrySettingsPanel = new ScannerEntrySettingsPanel();
    private final PreOpenRepositionSettingsPanel preOpenRepositionSettingsPanel = new PreOpenRepositionSettingsPanel();
    private final PositionValidationSettingsPanel validationSettingsPanel = new PositionValidationSettingsPanel();
    private final FundsPolicySettingsPanel fundsPolicySettingsPanel = new FundsPolicySettingsPanel();
    private final TaxSettingsPanel taxSettingsPanel = new TaxSettingsPanel();
    private final AppSettingsService appSettingsService;
    private transient Function<ConnectionRequest, ConnectionResult> connectionVerifier;
    private transient Function<Path, StrategyTransferResult> strategyExportHandler;
    private transient Function<Path, StrategyTransferResult> strategyImportHandler;
    private transient Runnable deleteAllDataHandler;
    private transient Runnable alpacaAccountChangedHandler;
    private final Map<ApplicationMode, String[]> credentialCache = new EnumMap<>(ApplicationMode.class);
    private final Map<ApplicationMode, String[]> appliedCredentialCache = new EnumMap<>(ApplicationMode.class);
    private ApplicationMode displayedCredentialMode = ApplicationMode.PAPER;
    private boolean suppressModeSwitchHandling;
    private final Color defaultApiLabelColor = UIManager.getColor("Label.foreground");
    private AppSettingsService.AppSettings appliedSettings = new AppSettingsService.AppSettings(
            "",
            true,
            AppSettingsService.DEFAULT_AUTO_PAUSE_POLLING_WHEN_MARKET_CLOSED,
            AppSettingsService.DEFAULT_EXTENDED_HOURS_TRADING_ENABLED,
            BrokerType.ALPACA,
            ApplicationMode.PAPER,
            AppSettingsService.DEFAULT_ALLOW_DUPLICATE_SYMBOL_STRATEGIES,
            AppSettingsService.DEFAULT_EMAIL_ON_BUY_EXPECTED,
            AppSettingsService.DEFAULT_EMAIL_ON_SELL_EXECUTED,
            AppSettingsService.DEFAULT_STRATEGY_POLLING_SECONDS,
            AppSettingsService.DEFAULT_REPEAT_CYCLE_AFTER_PROFIT_EXIT_ENABLED,
            AppSettingsService.DEFAULT_RESUBMIT_ON_EXPIRY_ENABLED,
            AppSettingsService.DEFAULT_MANUAL_BUY_TIME_IN_FORCE,
            AppSettingsService.DEFAULT_VALIDATION_BATCH_WINDOW_SECONDS,
            AppSettingsService.DEFAULT_MAX_VALIDATION_ATTEMPTS_BEFORE_PAUSE,
            AppSettingsService.DEFAULT_ADAPTIVE_PACING_ENABLED,
            AppSettingsService.DEFAULT_ADAPTIVE_PACING_MAX_MULTIPLIER
    );
    private boolean savedDuringOpen;

    public SettingsDialog(JFrame owner) {
        this(owner, new AppSettingsService());
    }

    SettingsDialog(JFrame owner, AppSettingsService appSettingsService) {
        super(owner, "Settings", true);
        DialogCloseActions.bindEscapeToClose(this);
        this.appSettingsService = appSettingsService;
        setLayout(new BorderLayout(SECTION_GAP, SECTION_GAP));

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(new EmptyBorder(OUTER_PADDING, OUTER_PADDING, 0, OUTER_PADDING));

        JPanel userPanel = createFormPanel("User Details");
        int userRow = 0;
        addFormRow(userPanel, userRow++, "User Email:", emailField, true);
        addFormRow(userPanel, userRow, "", mutedDescription(
                "NeuralArc sends every email to this address. Choose which ones under Communication."), false);
        communicationSettingsPanel.followRecipient(emailField);

        JPanel apiPanel = createFormPanel("Alpaca API Details");
        int apiRow = 0;
        addFormRow(apiPanel, apiRow++, "Broker:", brokerBox, true);
        addFormRow(apiPanel, apiRow++, applicationModeLabel, appModeBox, true);
        addFormRow(apiPanel, apiRow++, apiKeyLabel, apiKeyField, true);
        addFormRow(apiPanel, apiRow++, apiSecretLabel, apiSecretField, true);
        saveCredentials.setSelected(true);
        saveCredentials.setEnabled(false);
        addFormRow(apiPanel, apiRow++, "Credential storage:", saveCredentials, true);
        DialogButtonStyles.apply(verifyConnectionButton, "icons/verify.svg");
        verifyConnectionButton.addActionListener(e -> verifyConnection());
        brokerBox.addActionListener(e -> updateBrokerControlState());
        appModeBox.addActionListener(e -> onModeChanged());
        JPanel connectionActions = new JPanel(new BorderLayout(FIELD_GAP, 0));
        connectionActions.setOpaque(false);
        connectionActions.add(connectionStatus, BorderLayout.CENTER);
        connectionActions.add(verifyConnectionButton, BorderLayout.EAST);
        addFormRow(apiPanel, apiRow, "Connection:", connectionActions, false);

        JPanel diagnosticsPanel = new JPanel(new GridBagLayout());
        diagnosticsPanel.setOpaque(false);
        JLabel diagnosticsDescription = mutedDescription(
                "Helps improve reliability by sending application performance and debug logs once daily when possible. "
                        + "Trading credentials, API secrets, and personal brokerage details are not included."
        );
        addFormRow(diagnosticsPanel, 0, "Diagnostics:", telemetryEnabled, true);
        addFormRow(diagnosticsPanel, 1, "", diagnosticsDescription, false);
        JLabel verboseApiJsonDescription = mutedDescription(
                "Pretty-prints every broker API request and response body (JSON) into the logs. This produces a very "
                        + "large volume of logs and consumes a lot of storage. Recommended: leave this OFF; enable only "
                        + "temporarily when debugging broker requests."
        );
        addFormRow(diagnosticsPanel, 2, "", verboseApiJsonLogging, true);
        addFormRow(diagnosticsPanel, 3, "", verboseApiJsonDescription, false);

        JPanel marketHoursPanel = new JPanel(new GridBagLayout());
        marketHoursPanel.setOpaque(false);
        GridBagConstraints marketHoursLabelConstraints = new GridBagConstraints();
        marketHoursLabelConstraints.gridx = 0;
        marketHoursLabelConstraints.gridy = 0;
        marketHoursLabelConstraints.weightx = 0.43;
        marketHoursLabelConstraints.fill = GridBagConstraints.HORIZONTAL;
        marketHoursLabelConstraints.anchor = GridBagConstraints.NORTHWEST;
        marketHoursLabelConstraints.insets = new Insets(0, 0, 0, FIELD_GAP);
        marketHoursPanel.add(new JLabel("Session Controls:"), marketHoursLabelConstraints);

        JLabel autoPauseDescription = mutedDescription(
                "Pauses strategy polling when the market session is closed. "
                        + "Eligible strategies resume automatically when the market reopens."
        );

        JLabel extendedHoursDescription = mutedDescription(
                "Allows eligible orders in pre-market and after-hours sessions. "
                        + "Extended hours can have wider spreads and lower liquidity."
        );

        JLabel allowDuplicateSymbolsDescription = mutedDescription(
                "<html>Lets one symbol be worked from several workspaces at once in the same mode. "
                        + "Off, a symbol may have only one live strategy per mode.<br>"
                        + "A workspace always holds at most one live row per symbol, whichever way this "
                        + "is set: the broker nets a symbol into a single position, so a second row in "
                        + "the same workspace would repeat the first one's entry price and P&amp;L. "
                        + "Created, active and paused rows count as live; completed, stopped, failed and "
                        + "archived rows are history and never block the symbol. All Stocks shows every "
                        + "workspace at once, so a symbol worked in two workspaces appears there twice."
                        + "</html>"
        );

        JPanel marketHoursContent = new JPanel();
        marketHoursContent.setLayout(new BoxLayout(marketHoursContent, BoxLayout.Y_AXIS));
        marketHoursContent.setOpaque(false);
        marketHoursContent.setBorder(new EmptyBorder(2, 0, 2, 0));
        autoPausePollingWhenMarketClosed.setAlignmentX(Component.LEFT_ALIGNMENT);
        autoPauseDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
        extendedHoursTradingEnabled.setAlignmentX(Component.LEFT_ALIGNMENT);
        extendedHoursDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
        allowDuplicateSymbolStrategies.setAlignmentX(Component.LEFT_ALIGNMENT);
        allowDuplicateSymbolsDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
        marketHoursContent.add(autoPausePollingWhenMarketClosed);
        marketHoursContent.add(Box.createVerticalStrut(6));
        marketHoursContent.add(autoPauseDescription);
        marketHoursContent.add(Box.createVerticalStrut(12));
        marketHoursContent.add(extendedHoursTradingEnabled);
        marketHoursContent.add(Box.createVerticalStrut(6));
        marketHoursContent.add(extendedHoursDescription);
        marketHoursContent.add(Box.createVerticalStrut(12));
        marketHoursContent.add(allowDuplicateSymbolStrategies);
        marketHoursContent.add(Box.createVerticalStrut(6));
        marketHoursContent.add(allowDuplicateSymbolsDescription);

        JPanel strategyDefaultsPanel = new JPanel(new GridBagLayout());
        strategyDefaultsPanel.setOpaque(false);
        JLabel strategyDefaultsDescription = mutedDescription(
                "Default values used when adding a new strategy or creating strategies from Smart Picks. "
                        + "You can still change values in each strategy dialog before saving."
        );
        JPanel strategyDefaultsContent = new JPanel();
        strategyDefaultsContent.setLayout(new BoxLayout(strategyDefaultsContent, BoxLayout.Y_AXIS));
        strategyDefaultsContent.setOpaque(false);
        strategyDefaultsContent.setBorder(new EmptyBorder(2, 0, 2, 0));
        defaultRepeatCycleAfterProfitExitEnabled.setAlignmentX(Component.LEFT_ALIGNMENT);
        defaultResubmitOnExpiryEnabled.setAlignmentX(Component.LEFT_ALIGNMENT);
        strategyDefaultsDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
        strategyDefaultsContent.add(defaultRepeatCycleAfterProfitExitEnabled);
        strategyDefaultsContent.add(Box.createVerticalStrut(6));
        strategyDefaultsContent.add(defaultResubmitOnExpiryEnabled);
        strategyDefaultsContent.add(Box.createVerticalStrut(8));
        strategyDefaultsContent.add(strategyDefaultsDescription);
        JLabel manualBuyTimeInForceDescription = mutedDescription(
                "Time in force sent with manual Buy More limit orders. "
                        + "DAY cancels the order at the session close; GTC leaves it working until it fills or you cancel it."
        );
        addFormRow(strategyDefaultsPanel, 0, "Default polling interval seconds:", defaultStrategyPollingSecondsField, true);
        addFormRow(strategyDefaultsPanel, 1, "Default cycle behavior:", strategyDefaultsContent, false);
        addFormRow(strategyDefaultsPanel, 2, "Manual buy time in force:", manualBuyTimeInForceBox, true);
        addFormRow(strategyDefaultsPanel, 3, "", manualBuyTimeInForceDescription, false);

        GridBagConstraints marketHoursContentConstraints = new GridBagConstraints();
        marketHoursContentConstraints.gridx = 1;
        marketHoursContentConstraints.gridy = 0;
        marketHoursContentConstraints.weightx = 0.57;
        marketHoursContentConstraints.fill = GridBagConstraints.HORIZONTAL;
        marketHoursContentConstraints.anchor = GridBagConstraints.NORTHWEST;
        marketHoursPanel.add(marketHoursContent, marketHoursContentConstraints);

        JPanel dangerZonePanel = new JPanel(new GridLayout(0, 1, FIELD_GAP, FIELD_GAP));
        dangerZonePanel.setBorder(createSectionBorder("Danger Zone"));
        JButton deleteAllDataButton = new JButton("Delete All Data");
        DialogButtonStyles.apply(deleteAllDataButton, "icons/delete.svg");
        deleteAllDataButton.setForeground(new Color(180, 30, 30));
        deleteAllDataButton.addActionListener(e -> deleteAllData());

        JLabel dangerDescription = new JLabel("Deletes local settings, credentials, strategies, and cached app data. This action cannot be undone.");
        dangerDescription.setForeground(TEXT_MUTED);
        dangerDescription.setFont(FontLoader.ui(java.awt.Font.PLAIN, 10f));
        dangerZonePanel.add(deleteAllDataButton);
        dangerZonePanel.add(dangerDescription);

        JPanel strategyTransferPanel = new JPanel(new GridLayout(0, 1, FIELD_GAP, FIELD_GAP));
        strategyTransferPanel.setBorder(createSectionBorder("Strategy Transfer"));
        DialogButtonStyles.apply(exportStrategiesButton, "icons/save.svg");
        DialogButtonStyles.apply(importStrategiesButton, "icons/apply.svg");
        exportStrategiesButton.addActionListener(e -> exportStrategies());
        importStrategiesButton.addActionListener(e -> importStrategies());
        JLabel transferDescription = mutedDescription(
                "Exports and imports strategy JSON only. Settings, credentials, orders, and logs are not included."
        );
        strategyTransferPanel.add(exportStrategiesButton);
        strategyTransferPanel.add(importStrategiesButton);
        strategyTransferPanel.add(transferDescription);

        content.add(userPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(createCollapsibleSection("Communication", communicationSettingsPanel, true));
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(apiPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(aiRecommendationSettingsPanel);
        content.add(preOpenRepositionSettingsPanel);
        content.add(scannerEntrySettingsPanel);
        content.add(agentSettingsPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(validationSettingsPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(fundsPolicySettingsPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(taxSettingsPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(createCollapsibleSection("Diagnostics Log Sharing", diagnosticsPanel, true));
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(createCollapsibleSection("Trading Hours", marketHoursPanel, true));
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(createCollapsibleSection("Strategy Defaults", strategyDefaultsPanel, true));
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(strategyTransferPanel);
        content.add(Box.createVerticalStrut(SECTION_GAP));
        content.add(dangerZonePanel);

        JScrollPane contentScroll = new JScrollPane(content);
        contentScroll.setBorder(null);
        contentScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        contentScroll.getVerticalScrollBar().setUnitIncrement(16);
        contentScroll.getViewport().setBackground(DIALOG_BG);
        contentScroll.setPreferredSize(DialogSizing.preferredViewportSize(content, 680, 420, 1000, 680));
        add(contentScroll, BorderLayout.CENTER);

        JPanel actions = new JPanel(new BorderLayout());
        actions.setBorder(new EmptyBorder(0, OUTER_PADDING, OUTER_PADDING, OUTER_PADDING));
        JButton helpFaq = new JButton("Help & FAQ");
        DialogButtonStyles.apply(helpFaq, "icons/faqs.svg");
        helpFaq.addActionListener(e -> new HelpDialog(owner).setVisible(true));
        JButton encryptSave = new JButton("Encrypt, Save and Close");
        DialogButtonStyles.apply(encryptSave, "icons/save.svg");
        encryptSave.addActionListener(e -> executeSaveAndClose(this::saveAll, this::closeDialog));
        JButton close = new JButton("Close");
        DialogButtonStyles.apply(close, "icons/close.svg");
        close.addActionListener(e -> closeDialog());
        JPanel rightActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightActions.add(encryptSave);
        rightActions.add(close);
        actions.add(helpFaq, BorderLayout.WEST);
        actions.add(rightActions, BorderLayout.EAST);
        add(actions, BorderLayout.SOUTH);

        applyDialogTheme();

        loadAll();
        updateBrokerControlState();
        DialogSizing.packAndFitTall(this, 760, 560);
        setResizable(true);
        setLocationRelativeTo(owner);
    }

    public void setConnectionVerifier(Function<ConnectionRequest, ConnectionResult> connectionVerifier) {
        this.connectionVerifier = connectionVerifier;
    }

    public void setStrategyExportHandler(Function<Path, StrategyTransferResult> strategyExportHandler) {
        this.strategyExportHandler = strategyExportHandler;
    }

    public void setStrategyImportHandler(Function<Path, StrategyTransferResult> strategyImportHandler) {
        this.strategyImportHandler = strategyImportHandler;
    }

    public void setDeleteAllDataHandler(Runnable deleteAllDataHandler) {
        this.deleteAllDataHandler = deleteAllDataHandler;
    }

    public void setAlpacaAccountChangedHandler(Runnable alpacaAccountChangedHandler) {
        this.alpacaAccountChangedHandler = alpacaAccountChangedHandler;
    }

    public String getEndpoint() { return endpointField.getText().trim(); }
    public boolean telemetryEnabled() { return telemetryEnabled.isSelected(); }
    public boolean diagnosticLogSharingEnabled() { return telemetryEnabled.isSelected(); }
    public boolean autoPausePollingWhenMarketClosed() { return autoPausePollingWhenMarketClosed.isSelected(); }
    public boolean extendedHoursTradingEnabled() { return extendedHoursTradingEnabled.isSelected(); }
    public boolean allowDuplicateSymbolStrategies() { return allowDuplicateSymbolStrategies.isSelected(); }
    public int defaultStrategyPollingSeconds() { return parsePollingSecondsOrDefault(defaultStrategyPollingSecondsField.getText()); }
    public boolean defaultRepeatCycleAfterProfitExitEnabled() { return defaultRepeatCycleAfterProfitExitEnabled.isSelected(); }
    public boolean defaultResubmitOnExpiryEnabled() { return defaultResubmitOnExpiryEnabled.isSelected(); }
    public TimeInForce manualBuyTimeInForce() {
        Object selected = manualBuyTimeInForceBox.getSelectedItem();
        return selected instanceof TimeInForce timeInForce ? timeInForce : AppSettingsService.DEFAULT_MANUAL_BUY_TIME_IN_FORCE;
    }
    public boolean emailOnBuyExpected() { return emailOnBuyExpected.isSelected(); }
    public boolean emailOnSellExecuted() { return emailOnSellExecuted.isSelected(); }
    public boolean saveCredentials() { return saveCredentials.isSelected(); }
    public BrokerType brokerType() { return (BrokerType) brokerBox.getSelectedItem(); }
    public ApplicationMode applicationMode() {
        ApplicationMode mode = (ApplicationMode) appModeBox.getSelectedItem();
        return mode == null ? ApplicationMode.PAPER : mode;
    }
    public BrokerType appliedBrokerType() { return appliedSettings.brokerType(); }
    public ApplicationMode appliedApplicationMode() { return appliedSettings.applicationMode(); }
    public boolean appliedExtendedHoursTradingEnabled() { return appliedSettings.extendedHoursTradingEnabled(); }
    public boolean appliedAutoPausePollingWhenMarketClosed() { return appliedSettings.autoPausePollingWhenMarketClosed(); }
    public boolean appliedAllowDuplicateSymbolStrategies() { return appliedSettings.allowDuplicateSymbolStrategies(); }
    public int appliedDefaultStrategyPollingSeconds() { return appliedSettings.defaultStrategyPollingSeconds(); }
    public boolean appliedDefaultRepeatCycleAfterProfitExitEnabled() { return appliedSettings.defaultRepeatCycleAfterProfitExitEnabled(); }
    public boolean appliedDefaultResubmitOnExpiryEnabled() { return appliedSettings.defaultResubmitOnExpiryEnabled(); }
    public TimeInForce appliedManualBuyTimeInForce() { return appliedSettings.manualBuyTimeInForce(); }
    public String getUserEmail() { return emailField.getText().trim(); }
    public String getApiKey() { return apiKeyField.getText().trim(); }
    public String getApiSecret() { return new String(apiSecretField.getPassword()); }
    public String appliedUserEmail() { return appliedSettings.userEmail(); }
    public String savedApiKey(ApplicationMode mode) {
        String[] creds = appliedCredentialCache.get(mode == null ? ApplicationMode.PAPER : mode);
        return creds == null ? "" : creds[0];
    }
    public String savedApiSecret(ApplicationMode mode) {
        String[] creds = appliedCredentialCache.get(mode == null ? ApplicationMode.PAPER : mode);
        return creds == null ? "" : creds[1];
    }
    public boolean wasSavedDuringOpen() { return savedDuringOpen; }public void prepareForOpen() {
        savedDuringOpen = false;
        loadAll();
        updateBrokerControlState();
    }
    public void selectBrokerAndMode(BrokerType brokerType, ApplicationMode mode) {
        suppressModeSwitchHandling = true;
        if (brokerType != null) {
            brokerBox.setSelectedItem(brokerType);
        }
        if (mode != null) {
            appModeBox.setSelectedItem(mode);
        }
        displayedCredentialMode = applicationMode();
        applyModeCredentialsToFields(displayedCredentialMode);
        suppressModeSwitchHandling = false;
        updateBrokerControlState();
    }
    public boolean hasRequiredSettings() {
        if (getUserEmail().isBlank()) {
            return false;
        }
        return !getApiKey().isBlank() && !getApiSecret().isBlank();
    }

    public void markConnectionStatus(boolean connected, String message) {
        connectionStatus.setText(message);
        connectionStatus.setForeground(connected ? new Color(34, 139, 34) : new Color(180, 30, 30));
    }

    private boolean saveAll() {
        String email = getUserEmail();
        if (email.isBlank()) {
            JOptionPane.showMessageDialog(this, "Please enter user email before saving.", "Missing Email", JOptionPane.WARNING_MESSAGE);
            return false;
        }

        cacheCurrentModeCredentials();
        int pollingSeconds = parsePollingSecondsForSave(defaultStrategyPollingSecondsField.getText());
        if (pollingSeconds < 1) {
            JOptionPane.showMessageDialog(this,
                    "Default polling interval must be greater than zero seconds.",
                    "Invalid Polling Interval",
                    JOptionPane.WARNING_MESSAGE);
            return false;
        }
        String paperKey = apiKeyForMode(ApplicationMode.PAPER, email);
        String liveKey = apiKeyForMode(ApplicationMode.LIVE, email);
        if (!paperKey.isBlank() && !liveKey.isBlank() && paperKey.equals(liveKey)) {
            JOptionPane.showMessageDialog(this,
                    "Paper and Live API keys must be different.",
                    "Duplicate API Key",
                    JOptionPane.WARNING_MESSAGE);
            return false;
        }

        List<AlpacaCredentialChangeSupport.ApiKeyChange> apiKeyChanges =
                AlpacaCredentialChangeSupport.changedApiKeys(appliedCredentialCache, credentialCache);
        boolean resetTradingDataAfterSave = false;
        if (!apiKeyChanges.isEmpty()) {
            ApiKeyChangeDecision decision = promptForApiKeyChangeDecision(apiKeyChanges);
            if (decision == ApiKeyChangeDecision.CANCEL) {
                return false;
            }
            resetTradingDataAfterSave = decision == ApiKeyChangeDecision.DIFFERENT_ACCOUNT;
        }

        String communicationProblem = communicationSettingsPanel.validationError();
        if (communicationProblem != null) {
            JOptionPane.showMessageDialog(this, communicationProblem, "Communication", JOptionPane.WARNING_MESSAGE);
            return false;
        }

        try {
            appSettingsService.save(new AppSettingsService.AppSettings(
                    email,
                    telemetryEnabled(),
                    autoPausePollingWhenMarketClosed(),
                    extendedHoursTradingEnabled(),
                    brokerType() == null ? BrokerType.ALPACA : brokerType(),
                    applicationMode(),
                    allowDuplicateSymbolStrategies(),
                    emailOnBuyExpected(),
                    emailOnSellExecuted(),
                    pollingSeconds,
                    defaultRepeatCycleAfterProfitExitEnabled(),
                    defaultResubmitOnExpiryEnabled(),
                    manualBuyTimeInForce(),
                    validationSettingsPanel.validationBatchWindowSeconds(),
                    validationSettingsPanel.maxValidationAttemptsBeforePause(),
                    validationSettingsPanel.adaptivePacingEnabled(),
                    validationSettingsPanel.adaptivePacingMaxMultiplier()
            ));
            appSettingsService.saveEndpoint(getEndpoint());
            appSettingsService.saveVerboseApiJsonLoggingEnabled(verboseApiJsonLogging.isSelected());
            com.neuralarc.api.ApiRequestLogConfig.setVerboseJsonLogging(verboseApiJsonLogging.isSelected());
            appSettingsService.saveAiRecommendationSettings(aiRecommendationSettingsPanel.settings());
            appSettingsService.savePreOpenRepositionSettings(preOpenRepositionSettingsPanel.settings());
            appSettingsService.saveScannerEntrySettings(scannerEntrySettingsPanel.settings());
            appSettingsService.saveFundsPolicySettings(fundsPolicySettingsPanel.settings());
            appSettingsService.saveTaxBracket(taxSettingsPanel.bracket());
            appSettingsService.saveAgentSettings(agentSettingsPanel.settings());
            appSettingsService.savePortfolioEmailSettings(communicationSettingsPanel.portfolioEmailSettings());
            for (ApplicationMode mode : ApplicationMode.values()) {
                String[] creds = credentialCache.get(mode);
                if (creds == null) {
                    continue;
                }
                String key = creds[0] == null ? "" : creds[0].trim();
                String secret = creds[1] == null ? "" : creds[1];
                if (key.isBlank() || secret.isBlank()) {
                    continue;
                }
                appSettingsService.saveCredentials(mode, key, secret);
            }
            appliedSettings = appSettingsService.load();
            validationSettingsPanel.populate(appliedSettings);
            syncAppliedCredentialCache();
            savedDuringOpen = true;
            if (resetTradingDataAfterSave && alpacaAccountChangedHandler != null) {
                alpacaAccountChangedHandler.run();
            }
            JOptionPane.showMessageDialog(this, "Settings saved successfully.", "Saved", JOptionPane.INFORMATION_MESSAGE);
            return true;
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to save settings.", "Error", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    private ApiKeyChangeDecision promptForApiKeyChangeDecision(List<AlpacaCredentialChangeSupport.ApiKeyChange> changes) {
        String changedModes = changes.stream()
                .map(change -> change.mode().name())
                .reduce((left, right) -> left + ", " + right)
                .orElse("ALPACA");
        String message = "<html><body style='width:390px'>"
                + "<b>Alpaca API key changed for " + changedModes + ".</b><br><br>"
                + "If you rotated keys for the same Alpaca account, no strategy action is needed.<br><br>"
                + "If this is a different Alpaca account, local strategies and trade history will be cleared, "
                + "then the new account data will sync after reconnect."
                + "</body></html>";
        Object[] options = {
                "Keys Rotated - Keep Strategies",
                "Different Account - Reset Strategies",
                "Cancel"
        };
        int choice = JOptionPane.showOptionDialog(
                this,
                message,
                "Alpaca API Key Changed",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE,
                null,
                options,
                options[0]
        );
        return switch (choice) {
            case 0 -> ApiKeyChangeDecision.KEY_ROTATION;
            case 1 -> ApiKeyChangeDecision.DIFFERENT_ACCOUNT;
            default -> ApiKeyChangeDecision.CANCEL;
        };
    }

    private void loadAll() {
        suppressModeSwitchHandling = true;
        appliedSettings = appSettingsService.load();
        validationSettingsPanel.populate(appliedSettings);
        emailField.setText(appliedSettings.userEmail());
        endpointField.setText(appSettingsService.loadEndpoint());
        verboseApiJsonLogging.setSelected(appSettingsService.loadVerboseApiJsonLoggingEnabled());
        telemetryEnabled.setSelected(appliedSettings.telemetryEnabled());
        autoPausePollingWhenMarketClosed.setSelected(appliedSettings.autoPausePollingWhenMarketClosed());
        extendedHoursTradingEnabled.setSelected(appliedSettings.extendedHoursTradingEnabled());
        allowDuplicateSymbolStrategies.setSelected(appliedSettings.allowDuplicateSymbolStrategies());
        defaultStrategyPollingSecondsField.setText(String.valueOf(appliedSettings.defaultStrategyPollingSeconds()));
        defaultRepeatCycleAfterProfitExitEnabled.setSelected(appliedSettings.defaultRepeatCycleAfterProfitExitEnabled());
        defaultResubmitOnExpiryEnabled.setSelected(appliedSettings.defaultResubmitOnExpiryEnabled());
        manualBuyTimeInForceBox.setSelectedItem(appliedSettings.manualBuyTimeInForce());
        emailOnBuyExpected.setSelected(appliedSettings.emailOnBuyExpected());
        emailOnSellExecuted.setSelected(appliedSettings.emailOnSellExecuted());
        aiRecommendationSettingsPanel.populate(appSettingsService.loadAiRecommendationSettings());
        preOpenRepositionSettingsPanel.populate(appSettingsService.loadPreOpenRepositionSettings());
        scannerEntrySettingsPanel.populate(appSettingsService.loadScannerEntrySettings());
        fundsPolicySettingsPanel.populate(appSettingsService.loadFundsPolicySettings());
        taxSettingsPanel.populate(appSettingsService.loadTaxBracket());
        agentSettingsPanel.populate(appSettingsService.loadAgentSettings());
        communicationSettingsPanel.populatePortfolioEmail(appSettingsService.loadPortfolioEmailSettings());
        saveCredentials.setSelected(true);
        brokerBox.setSelectedItem(appliedSettings.brokerType());
        appModeBox.setSelectedItem(appliedSettings.applicationMode());

        String email = getUserEmail();
        if (!email.isBlank()) {
            for (ApplicationMode mode : ApplicationMode.values()) {
                credentialCache.put(mode, appSettingsService.loadCredentials(mode));
            }
        }
        displayedCredentialMode = applicationMode();
        applyModeCredentialsToFields(displayedCredentialMode);
        syncAppliedCredentialCache();
        suppressModeSwitchHandling = false;
    }

    private void onModeChanged() {
        if (suppressModeSwitchHandling) {
            return;
        }
        cacheCurrentModeCredentials();
        ApplicationMode selectedMode = applicationMode();
        applyModeCredentialsToFields(selectedMode);
        displayedCredentialMode = selectedMode;
    }

    private void cacheCurrentModeCredentials() {
        credentialCache.put(displayedCredentialMode, new String[]{getApiKey(), getApiSecret()});
    }

    private void applyModeCredentialsToFields(ApplicationMode mode) {
        String[] creds = credentialCache.get(mode);
        if (creds == null) {
            String email = getUserEmail();
            creds = email.isBlank() ? new String[]{"", ""} : appSettingsService.loadCredentials(mode);
            credentialCache.put(mode, creds);
        }
        apiKeyField.setText(creds[0]);
        apiSecretField.setText(creds[1]);
    }

    private String apiKeyForMode(ApplicationMode mode, String email) {
        String[] creds = credentialCache.get(mode);
        if (creds != null && creds[0] != null && !creds[0].isBlank()) {
            return creds[0].trim();
        }
        String[] loaded = appSettingsService.loadCredentials(mode);
        return loaded[0] == null ? "" : loaded[0].trim();
    }

    private void closeDialog() {
        setVisible(false);
    }

    private void deleteAllData() {
        String message = "<html><body style='width:340px'>"
                + "<b>Permanently delete all NeuralArc local data?</b><br><br>"
                + "The following will be erased from <code>" + APP_DATA_DIR + "</code>:<br>"
                + "• User settings and preferences<br>"
                + "• Saved API credentials (paper &amp; live)<br>"
                + "• All saved trading strategies<br>"
                + "• Analytics queue and app logs<br><br>"
                + "Any active strategies will stop immediately. Open positions will <b>not</b> be automatically closed.<br><br>"
                + "After deletion, open positions and orders from Alpaca will be reloaded automatically.<br><br>"
                + "This action <b>cannot be undone</b>."
                + "</body></html>";
        int choice = JOptionPane.showConfirmDialog(
                this,
                message,
                "Delete All Local Data",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }

        try {
            // 1. Truncate DB tables and reload from Alpaca via the TradingFrame handler.
            if (deleteAllDataHandler != null) {
                deleteAllDataHandler.run();
            }

            // 2. Delete credential and settings files (but NOT neuralarc.db — its
            //    connection stays open; resetAllData() already cleared the tables).
            deleteNonDatabaseFiles(APP_DATA_DIR);

            // 3. Reset dialog UI state.
            credentialCache.clear();
            emailField.setText("");
            apiKeyField.setText("");
            apiSecretField.setText("");
            endpointField.setText(AppMetadata.analyticsEndpointDefault());
            telemetryEnabled.setSelected(true);
            autoPausePollingWhenMarketClosed.setSelected(AppSettingsService.DEFAULT_AUTO_PAUSE_POLLING_WHEN_MARKET_CLOSED);
            extendedHoursTradingEnabled.setSelected(AppSettingsService.DEFAULT_EXTENDED_HOURS_TRADING_ENABLED);
            allowDuplicateSymbolStrategies.setSelected(AppSettingsService.DEFAULT_ALLOW_DUPLICATE_SYMBOL_STRATEGIES);
            defaultStrategyPollingSecondsField.setText(String.valueOf(AppSettingsService.DEFAULT_STRATEGY_POLLING_SECONDS));
            defaultRepeatCycleAfterProfitExitEnabled.setSelected(AppSettingsService.DEFAULT_REPEAT_CYCLE_AFTER_PROFIT_EXIT_ENABLED);
            defaultResubmitOnExpiryEnabled.setSelected(AppSettingsService.DEFAULT_RESUBMIT_ON_EXPIRY_ENABLED);
            manualBuyTimeInForceBox.setSelectedItem(AppSettingsService.DEFAULT_MANUAL_BUY_TIME_IN_FORCE);
            emailOnBuyExpected.setSelected(AppSettingsService.DEFAULT_EMAIL_ON_BUY_EXPECTED);
            emailOnSellExecuted.setSelected(AppSettingsService.DEFAULT_EMAIL_ON_SELL_EXECUTED);
            aiRecommendationSettingsPanel.populate(AiRecommendationSettings.defaults());
            preOpenRepositionSettingsPanel.populate(com.neuralarc.model.PreOpenRepositionSettings.defaults());
            scannerEntrySettingsPanel.populate(com.neuralarc.model.ScannerEntrySettings.defaults());
            fundsPolicySettingsPanel.populate(com.neuralarc.model.FundsPolicySettings.defaults());
            taxSettingsPanel.populate(com.neuralarc.model.TaxBracket.NOT_SET);
            agentSettingsPanel.populate(com.neuralarc.model.AgentSettings.defaults());
            communicationSettingsPanel.populatePortfolioEmail(PortfolioEmailSettings.defaults());
            brokerBox.setSelectedItem(BrokerType.ALPACA);
            appModeBox.setSelectedItem(ApplicationMode.PAPER);
            displayedCredentialMode = ApplicationMode.PAPER;
            appliedSettings = new AppSettingsService.AppSettings(
                    "",
                    true,
                    AppSettingsService.DEFAULT_AUTO_PAUSE_POLLING_WHEN_MARKET_CLOSED,
                    AppSettingsService.DEFAULT_EXTENDED_HOURS_TRADING_ENABLED,
                    BrokerType.ALPACA,
                    ApplicationMode.PAPER,
                    AppSettingsService.DEFAULT_ALLOW_DUPLICATE_SYMBOL_STRATEGIES,
                    AppSettingsService.DEFAULT_EMAIL_ON_BUY_EXPECTED,
                    AppSettingsService.DEFAULT_EMAIL_ON_SELL_EXECUTED,
                    AppSettingsService.DEFAULT_STRATEGY_POLLING_SECONDS,
                    AppSettingsService.DEFAULT_REPEAT_CYCLE_AFTER_PROFIT_EXIT_ENABLED,
                    AppSettingsService.DEFAULT_RESUBMIT_ON_EXPIRY_ENABLED,
                    AppSettingsService.DEFAULT_MANUAL_BUY_TIME_IN_FORCE,
                    AppSettingsService.DEFAULT_VALIDATION_BATCH_WINDOW_SECONDS,
                    AppSettingsService.DEFAULT_MAX_VALIDATION_ATTEMPTS_BEFORE_PAUSE,
                    AppSettingsService.DEFAULT_ADAPTIVE_PACING_ENABLED,
                    AppSettingsService.DEFAULT_ADAPTIVE_PACING_MAX_MULTIPLIER
            );
            validationSettingsPanel.populate(appliedSettings);
            appliedCredentialCache.clear();
            connectionStatus.setText("All local data deleted — reloading from Alpaca…");
            connectionStatus.setForeground(TEXT_MUTED);
            updateBrokerControlState();
            JOptionPane.showMessageDialog(this,
                    "All local data deleted. Open positions and orders will be reloaded from Alpaca.",
                    "Deleted", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Failed to delete all local data.", "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Deletes all files under {@code root} except the SQLite database file
     * ({@code neuralarc.db}), which must remain accessible via the open JDBC
     * connection for the remainder of the session.
     */
    private void deleteNonDatabaseFiles(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder())
                    .filter(p -> !p.getFileName().toString().equals("neuralarc.db")
                              && !p.getFileName().toString().startsWith("neuralarc.db-"))
                    .forEach(path -> {
                        try {
                            if (!Files.isDirectory(path) || isEmptyDirectory(path)) {
                                Files.deleteIfExists(path);
                            }
                        } catch (IOException ex) {
                            throw new IllegalStateException("Failed to delete " + path, ex);
                        }
                    });
        } catch (IllegalStateException ex) {
            if (ex.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw ex;
        }
    }

    private static boolean isEmptyDirectory(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.findFirst().isEmpty();
        } catch (IOException ignored) {
            return false;
        }
    }

    private void verifyConnection() {
        if (connectionVerifier == null) {
            markConnectionStatus(false, "Verification unavailable");
            return;
        }
        ConnectionResult result = connectionVerifier.apply(new ConnectionRequest(brokerType(), applicationMode(), getApiKey(), getApiSecret()));
        markConnectionStatus(result.connected(), result.message());
    }

    /** Lets "Send a Snapshot Now" email the portfolio to the User Email on screen, saved or not. */
    public void setPortfolioSnapshotSender(java.util.function.Consumer<String> sender) {
        communicationSettingsPanel.setSendNowHandler(sender);
    }

    public PortfolioEmailSettings portfolioEmailSettings() {
        return communicationSettingsPanel.portfolioEmailSettings();
    }

    public AiRecommendationSettings aiRecommendationSettings() {
        return aiRecommendationSettingsPanel.settings();
    }

    /** The saved analyst-agent settings, for the frame that launches a run. */
    public com.neuralarc.model.AgentSettings appliedAgentSettings() {
        return appSettingsService.loadAgentSettings();
    }

    private void exportStrategies() {
        if (strategyExportHandler == null) {
            JOptionPane.showMessageDialog(this,
                    "Strategy export is unavailable right now.",
                    "Export Unavailable",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export Strategies");
        chooser.setSelectedFile(Path.of("strategies-export.json").toFile());
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path targetPath = chooser.getSelectedFile().toPath();
        StrategyTransferResult result = strategyExportHandler.apply(targetPath);
        JOptionPane.showMessageDialog(this,
                result.message(),
                result.success() ? "Export Complete" : "Export Failed",
                result.success() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
    }

    private void importStrategies() {
        if (strategyImportHandler == null) {
            JOptionPane.showMessageDialog(this,
                    "Strategy import is unavailable right now.",
                    "Import Unavailable",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Import Strategies");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path sourcePath = chooser.getSelectedFile().toPath();
        StrategyTransferResult result = strategyImportHandler.apply(sourcePath);
        JOptionPane.showMessageDialog(this,
                result.message(),
                result.success() ? "Import Complete" : "Import Failed",
                result.success() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
    }

    private void updateBrokerControlState() {
        apiKeyField.setEnabled(true);
        apiSecretField.setEnabled(true);
        appModeBox.setEnabled(true);
        verifyConnectionButton.setEnabled(true);
        applyInputEnabledState(apiKeyField, true);
        applyInputEnabledState(apiSecretField, true);
        applicationModeLabel.setForeground(defaultApiLabelColor);
        apiKeyLabel.setForeground(defaultApiLabelColor);
        apiSecretLabel.setForeground(defaultApiLabelColor);
        if ("Connection not verified".equals(connectionStatus.getText()) || connectionStatus.getText().isBlank()) {
            connectionStatus.setText("Connection not verified");
            connectionStatus.setForeground(new Color(180, 30, 30));
        }
    }

    static boolean executeSaveAndClose(java.util.function.BooleanSupplier saveAction, Runnable closeAction) {
        if (!saveAction.getAsBoolean()) {
            return false;
        }
        closeAction.run();
        return true;
    }

    public record ConnectionRequest(BrokerType brokerType, ApplicationMode applicationMode, String apiKey, String apiSecret) {}

    public record ConnectionResult(boolean connected, String message) {}

    public record StrategyTransferResult(boolean success, String message) {}

    private enum ApiKeyChangeDecision {
        KEY_ROTATION,
        DIFFERENT_ACCOUNT,
        CANCEL
    }

    private JPanel createFormPanel(String title) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setOpaque(false);
        panel.setBorder(createSectionBorder(title));
        return panel;
    }

    private void addFormRow(JPanel panel, int row, String labelText, JComponent valueComponent, boolean singleLine) {
        JLabel label = new JLabel(labelText);
        addFormRow(panel, row, label, valueComponent, singleLine);
    }

    private void addFormRow(JPanel panel, int row, JLabel label, JComponent valueComponent, boolean singleLine) {
        label.setHorizontalAlignment(SwingConstants.LEFT);
        label.setPreferredSize(new Dimension(FORM_LABEL_COLUMN_WIDTH, label.getPreferredSize().height));

        GridBagConstraints labelGbc = new GridBagConstraints();
        labelGbc.gridx = 0;
        labelGbc.gridy = row;
        labelGbc.weightx = 0;
        labelGbc.fill = GridBagConstraints.NONE;
        labelGbc.anchor = GridBagConstraints.NORTHWEST;
        labelGbc.insets = new Insets(0, 0, FIELD_GAP, FIELD_GAP);

        GridBagConstraints valueGbc = new GridBagConstraints();
        valueGbc.gridx = 1;
        valueGbc.gridy = row;
        valueGbc.weightx = 1;
        valueGbc.fill = GridBagConstraints.HORIZONTAL;
        valueGbc.anchor = GridBagConstraints.NORTHWEST;
        valueGbc.insets = new Insets(0, 0, FIELD_GAP, 0);

        if (!singleLine) {
            valueGbc.fill = GridBagConstraints.BOTH;
            valueGbc.weighty = 1;
        } else {
            constrainFormValueWidth(valueComponent);
        }

        panel.add(label, labelGbc);
        panel.add(valueComponent, valueGbc);
    }

    private void constrainFormValueWidth(JComponent component) {
        if (component instanceof JTextField
                || component instanceof JPasswordField
                || component instanceof JComboBox) {
            Dimension preferred = component.getPreferredSize();
            int width = Math.min(FORM_VALUE_COLUMN_WIDTH, preferred.width > 0 ? preferred.width : FORM_VALUE_COLUMN_WIDTH);
            component.setPreferredSize(new Dimension(width, preferred.height));
            component.setMaximumSize(new Dimension(width, preferred.height));
        }
    }

    private JLabel mutedDescription(String text) {
        JLabel label = new JLabel("<html><div style='width:360px;'>" + text + "</div></html>");
        label.putClientProperty("neuralarc.mutedDescription", Boolean.TRUE);
        return label;
    }

    private JComponent createCollapsibleSection(String title, JComponent sectionContent, boolean initiallyExpanded) {
        JPanel container = new JPanel(new BorderLayout(0, 8));
        container.setOpaque(false);
        container.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(INPUT_BORDER, 1, true),
                new EmptyBorder(10, 12, 10, 12)
        ));

        JButton toggleButton = new JButton();
        toggleButton.setOpaque(false);
        toggleButton.setContentAreaFilled(false);
        toggleButton.setBorderPainted(false);
        toggleButton.setFocusPainted(false);
        toggleButton.setHorizontalAlignment(SwingConstants.LEFT);
        toggleButton.setFont(FontLoader.ui(Font.BOLD, 12f));
        toggleButton.setForeground(TEXT_PRIMARY);
        toggleButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        toggleButton.setMargin(new Insets(0, 0, 0, 0));

        JPanel contentWrapper = new JPanel(new BorderLayout());
        contentWrapper.setOpaque(false);
        contentWrapper.add(sectionContent, BorderLayout.CENTER);
        contentWrapper.setVisible(initiallyExpanded);

        updateCollapsibleSectionButton(toggleButton, title, initiallyExpanded);
        toggleButton.addActionListener(e -> {
            boolean expanded = !contentWrapper.isVisible();
            contentWrapper.setVisible(expanded);
            updateCollapsibleSectionButton(toggleButton, title, expanded);
            container.revalidate();
            container.repaint();
            DialogSizing.packAndFitTall(this, 760, 560);
        });

        container.add(toggleButton, BorderLayout.NORTH);
        container.add(contentWrapper, BorderLayout.CENTER);
        return container;
    }

    private void updateCollapsibleSectionButton(JButton button, String title, boolean expanded) {
        button.setText((expanded ? "▼  " : "▶  ") + title);
    }

    private void syncAppliedCredentialCache() {
        appliedCredentialCache.clear();
        String email = appliedSettings.userEmail();
        if (email == null || email.isBlank()) {
            for (ApplicationMode mode : ApplicationMode.values()) {
                appliedCredentialCache.put(mode, new String[]{"", ""});
            }
            return;
        }
        for (ApplicationMode mode : ApplicationMode.values()) {
            appliedCredentialCache.put(mode, appSettingsService.loadCredentials(mode));
        }
    }


    private Border createSectionBorder(String title) {
        TitledBorder border = new TitledBorder(title);
        border.setTitleColor(ThemeColors.color("NeuralArc.Section.titleForeground", TEXT_PRIMARY));
        border.setTitleFont(FontLoader.ui(Font.BOLD, 12f));
        return withInnerPadding(border);
    }

    private void applyDialogTheme() {
        applyThemeRecursively(getContentPane());
        getContentPane().setBackground(DIALOG_BG);
    }

    private void applyThemeRecursively(Component component) {
        component.setFont(FontLoader.ui(Font.PLAIN, 12f));
        if (component instanceof JPanel panel) {
            panel.setBackground(DIALOG_BG);
        }
        if (component instanceof JLabel label) {
            if (Boolean.TRUE.equals(label.getClientProperty("neuralarc.mutedDescription"))) {
                label.setForeground(TEXT_MUTED);
                label.setFont(FontLoader.ui(Font.PLAIN, 11f));
            } else {
                label.setForeground(TEXT_PRIMARY);
            }
        }
        if (component instanceof JTextField field) {
            styleInput(field);
        }
        if (component instanceof JPasswordField field) {
            styleInput(field);
        }
        if (component instanceof JComboBox<?> comboBox) {
            comboBox.setBackground(INPUT_BG);
            comboBox.setForeground(TEXT_PRIMARY);
            comboBox.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(INPUT_BORDER, 1, true),
                    new EmptyBorder(3, 6, 3, 6)
            ));
        }
        if (component instanceof JCheckBox checkBox) {
            checkBox.setBackground(DIALOG_BG);
            checkBox.setForeground(TEXT_PRIMARY);
        }
        if (component instanceof JButton button) {
            button.setFont(FontLoader.ui(Font.BOLD, 12f));
        }

        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                applyThemeRecursively(child);
            }
        }
    }

    private void styleInput(JTextField input) {
        input.setBackground(INPUT_BG);
        input.setForeground(TEXT_PRIMARY);
        input.setCaretColor(TEXT_PRIMARY);
        input.setDisabledTextColor(INPUT_DISABLED_TEXT);
        input.setSelectionColor(new Color(114, 130, 176));
        input.setSelectedTextColor(TEXT_PRIMARY);
        input.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(INPUT_BORDER, 1, true),
                new EmptyBorder(4, 8, 4, 8)
        ));
    }

    private void applyInputEnabledState(JTextField input, boolean enabled) {
        input.setBackground(enabled ? INPUT_BG : INPUT_DISABLED_BG);
        input.setForeground(enabled ? TEXT_PRIMARY : INPUT_DISABLED_TEXT);
        input.setCaretColor(enabled ? TEXT_PRIMARY : INPUT_DISABLED_TEXT);
        input.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(enabled ? INPUT_BORDER : INPUT_DISABLED_BORDER, 1, true),
                new EmptyBorder(4, 8, 4, 8)
        ));
    }

    private int parsePollingSecondsForSave(String value) {
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private int parsePollingSecondsOrDefault(String value) {
        int parsed = parsePollingSecondsForSave(value);
        if (parsed < 1) {
            return AppSettingsService.DEFAULT_STRATEGY_POLLING_SECONDS;
        }
        return parsed;
    }

    private static Border withInnerPadding(Border border) {
        return BorderFactory.createCompoundBorder(border, new EmptyBorder(SECTION_INNER_PADDING, SECTION_INNER_PADDING, SECTION_INNER_PADDING, SECTION_INNER_PADDING));
    }
}
