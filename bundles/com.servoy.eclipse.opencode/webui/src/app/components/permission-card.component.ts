import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  afterNextRender,
  Injector,
  computed,
  effect,
  inject,
  input,
  output,
  signal,
  viewChild
} from '@angular/core';

import { FormsModule } from '@angular/forms';

import { PermissionDecision, PermissionRequest } from '../models/opencode.models';

export interface PermissionDecideEvent {
  decision: PermissionDecision;
  message?: string;
}

const COLLAPSED_RESOURCES = 5;

@Component({
  selector: 'svy-permission-card',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  templateUrl: './permission-card.component.html',
  styleUrl: './permission-card.component.scss'
})
export class PermissionCardComponent {
  readonly request = input.required<PermissionRequest>();
  readonly busy = input(false);
  readonly sourceLabel = input<string | null>(null);

  readonly decide = output<PermissionDecideEvent>();

  private readonly injector = inject(Injector);
  private readonly primary = viewChild.required<ElementRef<HTMLButtonElement>>('primary');

  readonly showAll = signal(false);
  readonly reasonOpen = signal(false);
  readonly reason = signal('');

  readonly titleId = computed(() => `svy-perm-${this.request().id}-title`);
  readonly descId = computed(() => `svy-perm-${this.request().id}-desc`);

  readonly resources = computed(() => this.request().resources ?? []);
  readonly visibleResources = computed(() =>
    this.showAll() ? this.resources() : this.resources().slice(0, COLLAPSED_RESOURCES)
  );
  readonly hiddenCount = computed(() =>
    Math.max(0, this.resources().length - COLLAPSED_RESOURCES)
  );

  readonly saveHint = computed(() => {
    const save = this.request().save ?? [];
    return save.length > 0 ? `Saves: ${save.join(', ')}` : null;
  });

  constructor() {
    afterNextRender(() => this.primary().nativeElement.focus());
    let lastId: string | null = null;
    effect(() => {
      const id = this.request().id;
      if (lastId !== null && lastId !== id) {
        this.showAll.set(false);
        this.reasonOpen.set(false);
        this.reason.set('');
        afterNextRender(() => this.primary().nativeElement.focus(), { injector: this.injector });
      }
      lastId = id;
    });
  }

  toggleShowAll(): void {
    this.showAll.update((v) => !v);
  }

  toggleReason(): void {
    this.reasonOpen.update((v) => !v);
  }

  onReasonInput(value: string): void {
    this.reason.set(value);
  }

  choose(decision: PermissionDecision): void {
    if (this.busy()) {
      return;
    }
    if (decision === 'reject') {
      const message = this.reason().trim();
      this.decide.emit(message ? { decision, message } : { decision });
      return;
    }
    this.decide.emit({ decision });
  }

  resourceKey(index: number, resource: string): string {
    return `${index}:${resource}`;
  }
}
