import { ComponentFixture, TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it } from 'vitest';

import { PermissionCardComponent, PermissionDecideEvent } from './permission-card.component';
import { PermissionRequest } from '../models/opencode.models';

describe('PermissionCardComponent', () => {
  let fixture: ComponentFixture<PermissionCardComponent>;
  let component: PermissionCardComponent;
  let emitted: PermissionDecideEvent[];

  const request = (over: Partial<PermissionRequest> = {}): PermissionRequest => ({
    id: 'per_1',
    sessionID: 's1',
    action: 'servoy-git_gitCommit',
    resources: ['repo-a'],
    ...over
  });

  const root = () => fixture.nativeElement as HTMLElement;
  const text = () => root().textContent ?? '';
  const btn = (cls: string) => root().querySelector<HTMLButtonElement>(`button.${cls}`)!;
  const linkBtn = (label: string) =>
    Array.from(root().querySelectorAll<HTMLButtonElement>('button.link-btn')).find((b) =>
      (b.textContent ?? '').trim().startsWith(label)
    );

  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  async function setup(req: PermissionRequest = request(), inputs: { busy?: boolean; sourceLabel?: string | null } = {}) {
    await TestBed.configureTestingModule({ imports: [PermissionCardComponent] }).compileComponents();
    fixture = TestBed.createComponent(PermissionCardComponent);
    component = fixture.componentInstance;
    document.body.appendChild(root());
    emitted = [];
    component.decide.subscribe((e) => emitted.push(e));
    fixture.componentRef.setInput('request', req);
    if (inputs.busy !== undefined) {
      fixture.componentRef.setInput('busy', inputs.busy);
    }
    if (inputs.sourceLabel !== undefined) {
      fixture.componentRef.setInput('sourceLabel', inputs.sourceLabel);
    }
    await settle();
  }

  beforeEach(() => {
    TestBed.resetTestingModule();
    document.body.querySelectorAll('svy-permission-card').forEach((e) => e.remove());
  });

  describe('content', () => {
    it('renders the heading, action, message and resources', async () => {
      await setup(request({ message: 'Commit the changes?', resources: ['one', 'two'] }));
      expect(text()).toContain('Permission required');
      expect(text()).toContain('servoy-git_gitCommit');
      expect(text()).toContain('Commit the changes?');
      const items = Array.from(root().querySelectorAll('ul.perm-resources li')).map((l) => l.textContent!.trim());
      expect(items).toEqual(['one', 'two']);
    });

    it('omits the message and the resource list when absent', async () => {
      await setup(request({ resources: [] }));
      expect(root().querySelector('.perm-message')).toBeNull();
      expect(root().querySelector('ul.perm-resources')).toBeNull();
    });

    it('tolerates a request without a resources field', async () => {
      await setup({ id: 'p', sessionID: 's', action: 'a' } as unknown as PermissionRequest);
      expect(root().querySelector('ul.perm-resources')).toBeNull();
    });

    it('shows the requested-by line only when a source label is given', async () => {
      await setup(request(), { sourceLabel: 'Reviewer task' });
      expect(root().querySelector('.perm-source')!.textContent).toContain('Requested by Reviewer task');
    });

    it('has no requested-by line without a source label', async () => {
      await setup();
      expect(root().querySelector('.perm-source')).toBeNull();
    });

    it('renders untrusted action, message and resources as plain text', async () => {
      const evil = '<img src=x onerror="window.__pwned=1">';
      await setup(request({ action: evil, message: evil, resources: [evil] }));
      expect(root().querySelector('img')).toBeNull();
      expect(text()).toContain(evil);
      expect((window as unknown as Record<string, unknown>)['__pwned']).toBeUndefined();
    });
  });

  describe('resource truncation', () => {
    const many = Array.from({ length: 8 }, (_, i) => `res-${i}`);
    const items = () => root().querySelectorAll('ul.perm-resources li');

    it('shows the first five resources and a show-all toggle with the total', async () => {
      await setup(request({ resources: many }));
      expect(items()).toHaveLength(5);
      expect(linkBtn('Show all')!.textContent).toContain('(8)');
      expect(linkBtn('Show all')!.getAttribute('aria-expanded')).toBe('false');
    });

    it('show all reveals every resource and can be collapsed again', async () => {
      await setup(request({ resources: many }));
      linkBtn('Show all')!.click();
      await settle();
      expect(items()).toHaveLength(8);
      expect(linkBtn('Show fewer')!.getAttribute('aria-expanded')).toBe('true');
      linkBtn('Show fewer')!.click();
      await settle();
      expect(items()).toHaveLength(5);
    });

    it('has no toggle for five resources or fewer', async () => {
      await setup(request({ resources: many.slice(0, 5) }));
      expect(items()).toHaveLength(5);
      expect(linkBtn('Show')).toBeUndefined();
    });
  });

  describe('decisions', () => {
    it('Allow once emits once', async () => {
      await setup();
      btn('once').click();
      expect(emitted).toEqual([{ decision: 'once' }]);
    });

    it('Always allow emits always', async () => {
      await setup();
      btn('always').click();
      expect(emitted).toEqual([{ decision: 'always' }]);
    });

    it('Reject without a reason emits no message', async () => {
      await setup();
      btn('reject').click();
      expect(emitted).toEqual([{ decision: 'reject' }]);
      expect('message' in emitted[0]).toBe(false);
    });

    it('Reject with a reason emits the trimmed message', async () => {
      await setup();
      linkBtn('Add a reason')!.click();
      await settle();
      const area = root().querySelector<HTMLTextAreaElement>('textarea.perm-reason')!;
      area.value = '  too risky  ';
      area.dispatchEvent(new Event('input'));
      await settle();
      btn('reject').click();
      expect(emitted).toEqual([{ decision: 'reject', message: 'too risky' }]);
    });

    it('a whitespace-only reason is omitted', async () => {
      await setup();
      component.onReasonInput('   ');
      btn('reject').click();
      expect(emitted).toEqual([{ decision: 'reject' }]);
    });

    it('a reason does not leak into allow decisions', async () => {
      await setup();
      component.onReasonInput('nope');
      btn('once').click();
      btn('always').click();
      expect(emitted).toEqual([{ decision: 'once' }, { decision: 'always' }]);
    });

    it('the reason field is collapsed by default and toggles', async () => {
      await setup();
      expect(root().querySelector('textarea.perm-reason')).toBeNull();
      linkBtn('Add a reason')!.click();
      await settle();
      expect(root().querySelector('textarea.perm-reason')).not.toBeNull();
      expect(linkBtn('Hide reason')!.getAttribute('aria-expanded')).toBe('true');
      linkBtn('Hide reason')!.click();
      await settle();
      expect(root().querySelector('textarea.perm-reason')).toBeNull();
    });
  });

  describe('busy state', () => {
    it('disables the three decision buttons and sets aria-busy', async () => {
      await setup(request(), { busy: true });
      expect(btn('once').disabled).toBe(true);
      expect(btn('always').disabled).toBe(true);
      expect(btn('reject').disabled).toBe(true);
      expect(root().querySelector('.perm-card')!.getAttribute('aria-busy')).toBe('true');
    });

    it('does not emit while busy', async () => {
      await setup(request(), { busy: true });
      component.choose('once');
      component.choose('reject');
      expect(emitted).toEqual([]);
    });

    it('enables the buttons and clears aria-busy when not busy', async () => {
      await setup();
      expect(btn('once').disabled).toBe(false);
      expect(root().querySelector('.perm-card')!.getAttribute('aria-busy')).toBe('false');
    });

    it('re-enables the buttons when busy turns off', async () => {
      await setup(request(), { busy: true });
      fixture.componentRef.setInput('busy', false);
      await settle();
      expect(btn('once').disabled).toBe(false);
    });
  });

  describe('save hint', () => {
    it('lists the patterns to be saved on the Always allow button', async () => {
      await setup(request({ save: ['git commit *', 'git add *'] }));
      expect(btn('always').getAttribute('title')).toBe('Saves: git commit *, git add *');
      expect(btn('always').getAttribute('aria-description')).toBe('Saves: git commit *, git add *');
    });

    it('has no hint without save patterns', async () => {
      await setup(request({ save: [] }));
      expect(btn('always').hasAttribute('title')).toBe(false);
    });

    it('has no hint when save is undefined', async () => {
      await setup();
      expect(btn('always').hasAttribute('title')).toBe(false);
    });
  });

  describe('accessibility', () => {
    it('is an alertdialog labelled and described by its title and body', async () => {
      await setup();
      const card = root().querySelector('.perm-card')!;
      expect(card.getAttribute('role')).toBe('alertdialog');
      const labelledBy = card.getAttribute('aria-labelledby')!;
      const describedBy = card.getAttribute('aria-describedby')!;
      expect(labelledBy).toBe('svy-perm-per_1-title');
      expect(root().querySelector(`#${labelledBy}`)!.textContent).toContain('Permission required');
      expect(root().querySelector(`#${describedBy}`)!.textContent).toContain('servoy-git_gitCommit');
    });

    it('moves focus to the primary button on render', async () => {
      await setup();
      expect(document.activeElement).toBe(btn('once'));
    });

    it('Escape does not auto-reject', async () => {
      await setup();
      root().querySelector('.perm-card')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
      await settle();
      expect(emitted).toEqual([]);
    });

    it('all buttons are native buttons reachable by keyboard', async () => {
      await setup();
      const buttons = Array.from(root().querySelectorAll('button'));
      expect(buttons.length).toBeGreaterThanOrEqual(4);
      for (const b of buttons) {
        expect(b.getAttribute('type')).toBe('button');
        expect(b.tabIndex).toBeGreaterThanOrEqual(0);
      }
    });
  });

  describe('request change (card instance reused for the next queued request)', () => {
    it('updates the content and aria ids', async () => {
      await setup();
      fixture.componentRef.setInput('request', request({ id: 'per_2', action: 'bash', resources: ['ls'] }));
      await settle();
      expect(text()).toContain('bash');
      expect(root().querySelector('.perm-card')!.getAttribute('aria-labelledby')).toBe('svy-perm-per_2-title');
    });

    it('resets reason, reasonOpen and showAll when the request id changes', async () => {
      const many = Array.from({ length: 8 }, (_, i) => `r${i}`);
      await setup(request({ resources: many }));
      linkBtn('Show all')!.click();
      linkBtn('Add a reason')!.click();
      component.onReasonInput('old reason');
      await settle();
      expect(component.showAll()).toBe(true);
      expect(component.reasonOpen()).toBe(true);

      fixture.componentRef.setInput('request', request({ id: 'per_2', resources: many }));
      await settle();

      expect(component.showAll()).toBe(false);
      expect(component.reasonOpen()).toBe(false);
      expect(component.reason()).toBe('');
      expect(root().querySelector('textarea.perm-reason')).toBeNull();
      expect(root().querySelectorAll('ul.perm-resources li')).toHaveLength(5);
      btn('reject').click();
      expect(emitted).toEqual([{ decision: 'reject' }]);
    });

    it('keeps local state when the same request id is re-set with new data', async () => {
      await setup();
      component.onReasonInput('keep me');
      linkBtn('Add a reason')!.click();
      await settle();
      fixture.componentRef.setInput('request', request({ message: 'updated' }));
      await settle();
      expect(component.reason()).toBe('keep me');
      expect(component.reasonOpen()).toBe(true);
    });

    it('refocuses the primary button when the request id changes', async () => {
      await setup();
      (document.activeElement as HTMLElement).blur();
      expect(document.activeElement).not.toBe(btn('once'));
      fixture.componentRef.setInput('request', request({ id: 'per_2' }));
      await settle();
      expect(document.activeElement).toBe(btn('once'));
    });

    it('does not refocus when the id is unchanged', async () => {
      await setup();
      (document.activeElement as HTMLElement).blur();
      fixture.componentRef.setInput('request', request({ message: 'same id' }));
      await settle();
      expect(document.activeElement).not.toBe(btn('once'));
    });
  });

  it('does not throw NG0600 when inputs change', async () => {
    await setup();
    expect(() => {
      fixture.componentRef.setInput('busy', true);
      fixture.detectChanges();
      fixture.componentRef.setInput('sourceLabel', 'x');
      fixture.detectChanges();
      fixture.componentRef.setInput('request', request({ id: 'per_9', save: ['a'] }));
      fixture.detectChanges();
    }).not.toThrow();
  });
});
