using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using NovaPilot.Core;
using NovaPilot.Services;

namespace NovaPilot.Windows;

public sealed class HistoryItem
{
    public Conversation Conversation { get; init; } = null!;
    public string Title { get; init; } = "";
    public string Meta { get; init; } = "";
    public string Preview { get; init; } = "";
    public string TimeText { get; init; } = "";
}

public partial class HistoryWindow : Window
{
    private readonly AppController _controller;

    public HistoryWindow(AppController controller)
    {
        _controller = controller;
        InitializeComponent();
        Refresh();
        _controller.ConversationChanged += OnConversationChanged;
        _controller.ChatStateChanged += OnConversationChanged;
        Closed += (_, _) =>
        {
            _controller.ConversationChanged -= OnConversationChanged;
            _controller.ChatStateChanged -= OnConversationChanged;
        };
    }

    private void OnConversationChanged()
    {
        if (Dispatcher.CheckAccess()) Refresh();
        else Dispatcher.BeginInvoke(Refresh);
    }

    private void Refresh()
    {
        var mode = _controller.Settings.AssistantMode;
        var items = _controller.ConversationsForMode(mode)
            .OrderByDescending(c => c.UpdatedAt)
            .Select(c => new HistoryItem
            {
                Conversation = c,
                Title = string.IsNullOrWhiteSpace(c.Title) ? (c.Mode == AssistantMode.Chat ? "新对话" : "新任务") : c.Title,
                TimeText = c.UpdatedAt.ToString("MM-dd HH:mm"),
                Meta = BuildMeta(c),
                Preview = BuildPreview(c)
            })
            .ToList();
        var selectedId = (HistoryList.SelectedItem as HistoryItem)?.Conversation.Id;
        HistoryList.ItemsSource = items;
        CountText.Text = $"当前：{mode.Label()} · 共 {items.Count} 条（每种模式最多保留最近 {NovaPilot.Data.ConversationStore.MaxConversations} 条）";
        EmptyText.Visibility = items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (selectedId != null)
        {
            var currentId = _controller.CurrentConversation?.Id;
            HistoryList.SelectedItem = items.FirstOrDefault(i => i.Conversation.Id == currentId) ?? items.FirstOrDefault();
        }
        else
        {
            var currentId = _controller.CurrentConversation?.Id;
            HistoryList.SelectedItem = items.FirstOrDefault(i => i.Conversation.Id == currentId) ?? items.FirstOrDefault();
        }
        OpenButton.IsEnabled = HistoryList.SelectedItem != null;
        HistoryList.SelectionChanged -= HistoryList_SelectionChanged;
        HistoryList.SelectionChanged += HistoryList_SelectionChanged;
    }

    private static string BuildMeta(Conversation c)
    {
        var msgCount = c.Messages?.Count ?? 0;
        if (msgCount == 0) return "空会话";
        var lastAssistant = (c.Messages ?? new()).LastOrDefault(m => m.Role == MessageRole.Assistant);
        var status = lastAssistant?.Status switch
        {
            MessageStatus.Running => "执行中",
            MessageStatus.Stopped => "已停止",
            MessageStatus.Error => "出错",
            MessageStatus.WaitingUser => "等待回复",
            _ => ""
        };
        var suffix = string.IsNullOrEmpty(status) ? "" : $" · 最后状态：{status}";
        var modeTag = c.Mode == AssistantMode.Chat ? "对话" : "工作";
        return $"{modeTag} · {msgCount} 条消息{suffix}";
    }

    private static string BuildPreview(Conversation c)
    {
        var last = c.Messages?.LastOrDefault();
        if (last == null) return "暂无内容";
        string text;
        if (!string.IsNullOrWhiteSpace(last.Content)) text = last.Content;
        else if (last.Steps.Count > 0) text = last.Steps[^1].ActionSummary + " → " + last.Steps[^1].Result;
        else text = "（无内容）";
        text = text.Replace("\r", " ").Replace("\n", " ").Trim();
        return text.Length <= 90 ? text : text[..90] + "…";
    }

    private void HistoryList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        OpenButton.IsEnabled = HistoryList.SelectedItem != null;
    }

    private void OpenSelected()
    {
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务或对话进行中，暂时不能切换会话");
            return;
        }
        if (HistoryList.SelectedItem is not HistoryItem item) return;
        _controller.SelectConversation(item.Conversation.Id);
        Close();
    }

    private void OpenButton_Click(object sender, RoutedEventArgs e) => OpenSelected();

    private void HistoryList_MouseDoubleClick(object sender, MouseButtonEventArgs e) => OpenSelected();

    private void NewButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务或对话进行中，暂时不能新建会话");
            return;
        }
        _controller.NewConversation();
        Close();
    }

    private void DeleteButton_Click(object sender, RoutedEventArgs e)
    {
        if (HistoryList.SelectedItem is not HistoryItem item) return;
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务或对话进行中，暂时不能删除会话");
            return;
        }
        _controller.DeleteConversation(item.Conversation.Id);
        Refresh();
    }

    private void ClearButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务或对话进行中，暂时不能清空会话");
            return;
        }
        var confirm = MessageBox.Show(
            this,
            "确定要清空全部历史会话吗？\n这会同时删除「工作模式」和「对话模式」下本机保存的全部记录（包括任务步骤、个人观察报告），且无法恢复。",
            "清空历史会话",
            MessageBoxButton.YesNo,
            MessageBoxImage.Warning);
        if (confirm != MessageBoxResult.Yes) return;
        _controller.ClearAllConversations();
        Refresh();
    }

    private void CloseButton_Click(object sender, RoutedEventArgs e) => Close();

    private void Header_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState == MouseButtonState.Pressed) DragMove();
    }

    private void Window_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape) Close();
        else if (e.Key == Key.Enter) OpenSelected();
    }
}