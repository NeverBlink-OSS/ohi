// The input and output pickers: a button that opens a list with a search box.

/** A format in the list. The id is null for LinkML, which comes first. */
export interface PickerItem {
  id: string | null;
  label: string;
}

export class Picker {
  private readonly button: HTMLButtonElement;
  private readonly label: HTMLElement;
  private readonly popup: HTMLElement;
  private readonly search: HTMLInputElement;
  private readonly list: HTMLElement;
  /** What the user typed in the search box. Null until they type something. */
  private query: string | null = null;
  /** The options in the list, in order. */
  private shown: { item: PickerItem; el: HTMLElement }[] = [];
  /** Index into [[shown]] of the option the arrow keys are on. */
  private active = 0;

  /**
   * @param root the element with the button and the list
   * @param items the formats to list
   * @param selected the id of the selected format
   * @param onPick called when another format is picked, after the list closes
   */
  constructor(
    root: HTMLElement,
    private readonly items: () => PickerItem[],
    private readonly selected: () => string | null,
    private readonly onPick: (id: string | null) => void,
  ) {
    this.button = root.querySelector(".combo-button")!;
    this.label = root.querySelector(".combo-label")!;
    this.popup = root.querySelector(".combo-popup")!;
    this.search = root.querySelector(".combo-search")!;
    this.list = root.querySelector(".combo-list")!;

    // Stops the button taking focus from the search box, which would close the list before the
    // click. Enter and Space on the button still fire the click.
    this.button.addEventListener("mousedown", (e) => e.preventDefault());
    this.button.addEventListener("click", () => {
      if (this.isOpen()) this.close(true);
      else this.open();
    });
    this.button.addEventListener("keydown", (e) => {
      if ((e.key === "ArrowDown" || e.key === "ArrowUp") && !this.isOpen()) {
        e.preventDefault();
        this.open();
      }
    });

    // Close when focus leaves the button and the list.
    root.addEventListener("focusout", (e) => {
      if (!root.contains(e.relatedTarget as Node | null)) this.close();
    });

    this.search.addEventListener("input", () => {
      this.query = this.search.value;
      this.renderList();
    });

    this.search.addEventListener("keydown", (e) => {
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        this.setActive(this.active + (e.key === "ArrowDown" ? 1 : -1));
      } else if (e.key === "Enter") {
        e.preventDefault();
        const highlighted = this.shown[this.active];
        if (highlighted) this.pick(highlighted.item);
      } else if (e.key === "Escape") {
        // Stopped here, so it does not close a dialog around the picker.
        e.preventDefault();
        e.stopPropagation();
        this.close(true);
      }
    });
  }

  /** Show the selected format on the button. */
  render(): void {
    const id = this.selected();
    this.label.textContent = this.items().find((it) => it.id === id)?.label ?? "";
    if (this.isOpen()) this.renderList();
  }

  private isOpen(): boolean {
    return !this.popup.hidden;
  }

  private open(): void {
    this.popup.hidden = false;
    this.button.setAttribute("aria-expanded", "true");
    this.query = null;
    this.search.value = "";
    this.renderList();
    this.search.focus();
  }

  /** With `returnFocus`, focus goes back to the button, so keyboard users keep their place. */
  private close(returnFocus = false): void {
    if (!this.isOpen()) return;
    this.popup.hidden = true;
    this.button.setAttribute("aria-expanded", "false");
    this.search.removeAttribute("aria-activedescendant");
    this.query = null;
    this.shown = [];
    if (returnFocus) this.button.focus();
  }

  private pick(item: PickerItem): void {
    this.close(true);
    if (item.id !== this.selected()) this.onPick(item.id);
  }

  private renderList(): void {
    const query = (this.query ?? "").trim().toLowerCase();
    const items = this.items();
    const matches = query ? items.filter((it) => it.label.toLowerCase().includes(query)) : items;
    const selectedId = this.selected();

    this.list.innerHTML = "";
    this.shown = matches.map((item, i) => {
      const el = document.createElement("li");
      el.id = `${this.list.id}-${i}`;
      const on = item.id === selectedId;
      el.className = "combo-option" + (on ? " combo-option--selected" : "");
      // A line under LinkML
      if (item.id === null && matches.length > 1) el.classList.add("combo-option--apart");
      el.setAttribute("role", "option");
      el.setAttribute("aria-selected", String(on));
      el.textContent = item.label;
      // On mousedown, with the default stopped, so the search box keeps focus and the list stays open.
      el.addEventListener("mousedown", (e) => {
        e.preventDefault();
        this.pick(item);
      });
      el.addEventListener("mousemove", () => this.setActive(this.shown.findIndex((it) => it.el === el)));
      this.list.appendChild(el);
      return { item, el };
    });

    if (!this.shown.length) {
      const empty = document.createElement("li");
      empty.className = "combo-empty";
      empty.textContent = "No match";
      this.list.appendChild(empty);
      this.search.removeAttribute("aria-activedescendant");
      return;
    }
    // Start on the selected format, or on the first match once the user types.
    const start = this.query === null ? this.shown.findIndex((it) => it.item.id === selectedId) : 0;
    this.setActive(Math.max(0, start));
  }

  /** Move the keyboard highlight to `index`, wrapping round at both ends. */
  private setActive(index: number): void {
    if (!this.shown.length) return;
    this.active = (index + this.shown.length) % this.shown.length;
    this.shown.forEach((it, i) => it.el.classList.toggle("combo-option--active", i === this.active));
    const current = this.shown[this.active]!;
    this.search.setAttribute("aria-activedescendant", current.el.id);
    current.el.scrollIntoView({ block: "nearest" });
  }
}
