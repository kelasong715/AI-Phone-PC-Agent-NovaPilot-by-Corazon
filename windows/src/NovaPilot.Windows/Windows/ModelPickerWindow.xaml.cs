using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;

namespace NovaPilot.Windows;

public sealed class ModelItem
{
    public string Id { get; init; } = "";
    public Visibility CurrentVisibility { get; init; } = Visibility.Collapsed;
}

public partial class ModelPickerWindow : Window
{
    private readonly List<string> _allModels;
    private readonly string? _currentModel;
    private bool _closing;

    public string? SelectedModel { get; private set; }

    public ModelPickerWindow(IReadOnlyList<string> models, string? currentModel)
    {
        InitializeComponent();
        _allModels = models.ToList();
        _currentModel = currentModel;
        ApplyFilter("");
        Loaded += (_, _) =>
        {
            SearchBox.Focus();
            Keyboard.Focus(SearchBox);
        };
    }

    private void ApplyFilter(string query)
    {
        var q = (query ?? "").Trim();
        var filtered = q.Length == 0
            ? _allModels
            : _allModels.Where(m => m.Contains(q, StringComparison.OrdinalIgnoreCase)).ToList();
        var items = filtered.Select(m => new ModelItem
        {
            Id = m,
            CurrentVisibility = string.Equals(m, _currentModel, StringComparison.Ordinal) ? Visibility.Visible : Visibility.Collapsed
        }).ToList();
        ModelsList.ItemsSource = items;
        ModelsList.SelectedItem = null;
        CountText.Text = q.Length == 0
            ? $"扫描到 {_allModels.Count} 个模型，点选即填入"
            : $"共 {_allModels.Count} 个模型 · 匹配 {filtered.Count} 个";
        SearchPlaceholder.Visibility = SearchBox.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!IsInitialized) return;
        ApplyFilter(SearchBox.Text);
    }

    private void ModelsList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_closing) return;
        if (ModelsList.SelectedItem is ModelItem item)
        {
            _closing = true;
            SelectedModel = item.Id;
            try
            {
                DialogResult = true;
            }
            catch (InvalidOperationException)
            {
                Close();
            }
        }
    }

    private void CloseButton_Click(object sender, RoutedEventArgs e)
    {
        _closing = true;
        Close();
    }

    private void Header_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState == MouseButtonState.Pressed) DragMove();
    }

    private void Window_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            _closing = true;
            Close();
        }
    }
}