import { flushPromises, mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { defineComponent, h } from 'vue';

import UploadField from '@/components/UploadField.vue';

const mocks = vi.hoisted(() => ({
  upload: vi.fn(),
  message: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}));

vi.mock('@/api/file', () => ({ uploadFileApi: mocks.upload }));
vi.mock('element-plus', () => ({ ElMessage: mocks.message }));

const ElButtonStub = defineComponent({
  emits: ['click'],
  setup(_, { emit, slots }) {
    return () => h('button', { type: 'button', class: 'el-button-stub', onClick: () => emit('click') }, slots.default?.());
  },
});
const ElImageStub = defineComponent({
  props: { src: { type: String, default: '' } },
  setup(props) {
    return () => h('img', { class: 'el-image-stub', src: props.src });
  },
});

interface FieldProps {
  modelValue?: string;
  mode?: 'image' | 'file';
  directory?: string;
  maxSizeMb?: number;
  requirePublicUrl?: boolean;
  showSuccessToast?: boolean;
}

function mountField(props: FieldProps = {}) {
  return mount(UploadField, {
    props,
    global: {
      stubs: { 'el-button': ElButtonStub, 'el-image': ElImageStub, 'el-icon': true, 'el-dialog': true },
    },
  });
}

async function selectFile(wrapper: ReturnType<typeof mountField>, file: File) {
  const input = wrapper.find('input[type="file"]');
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true });
  await input.trigger('change');
  await flushPromises();
}

const file = () => new File(['x'], 'a.png', { type: 'image/png' });

describe('UploadField model emits', () => {
  afterEach(() => {
    vi.clearAllMocks();
  });

  it('emits a returned public URL to the model and uploaded, passing the directory through', async () => {
    mocks.upload.mockResolvedValue('https://cdn.example.com/a.png');
    const wrapper = mountField({ directory: 'avatar' });
    await selectFile(wrapper, file());

    expect(mocks.upload).toHaveBeenCalledWith(expect.any(File), 'avatar');
    expect(wrapper.emitted('update:modelValue')).toEqual([['https://cdn.example.com/a.png']]);
    expect(wrapper.emitted('uploaded')).toEqual([['https://cdn.example.com/a.png']]);
    expect(mocks.message.success).toHaveBeenCalledTimes(1);
  });

  it('private upload without requirePublicUrl still reports completion with an empty URL', async () => {
    mocks.upload.mockResolvedValue('');
    const wrapper = mountField({ modelValue: 'https://cdn.example.com/old.png' });
    await selectFile(wrapper, file());

    expect(mocks.upload).toHaveBeenCalledWith(expect.any(File), undefined);
    expect(wrapper.emitted('update:modelValue')).toEqual([['']]);
    expect(wrapper.emitted('uploaded')).toEqual([['']]);
    expect(mocks.message.warning).not.toHaveBeenCalled();
  });

  it('private upload with requirePublicUrl keeps the current value and emits nothing', async () => {
    mocks.upload.mockResolvedValue('');
    const wrapper = mountField({
      modelValue: '/admin-api/infra/file/1/get/old.png',
      mode: 'image',
      requirePublicUrl: true,
      showSuccessToast: false,
    });
    await selectFile(wrapper, file());

    expect(wrapper.emitted('update:modelValue')).toBeUndefined();
    expect(wrapper.emitted('uploaded')).toBeUndefined();
    expect(mocks.message.warning).toHaveBeenCalledTimes(1);
    expect(mocks.message.success).not.toHaveBeenCalled();
    expect(wrapper.find('img.el-image-stub').attributes('src')).toBe('/admin-api/infra/file/1/get/old.png');
  });

  it('emits nothing for oversize files or failed uploads', async () => {
    const wrapper = mountField({ maxSizeMb: 0 });
    await selectFile(wrapper, file());
    expect(mocks.upload).not.toHaveBeenCalled();
    expect(mocks.message.warning).toHaveBeenCalledTimes(1);

    mocks.upload.mockRejectedValue(new Error('network'));
    const failing = mountField();
    await selectFile(failing, file());
    expect(failing.emitted('update:modelValue')).toBeUndefined();
    expect(failing.emitted('uploaded')).toBeUndefined();
  });

  it('clear emits an empty model value', async () => {
    const wrapper = mountField({ modelValue: 'https://cdn.example.com/a.pdf' });
    await wrapper.findAll('button.el-button-stub').at(-1)?.trigger('click');
    expect(wrapper.emitted('update:modelValue')).toEqual([['']]);
  });
});

describe('UploadField preview safety', () => {
  it('links a relative public URL resolved against the current origin', () => {
    const rel = '/admin-api/infra/file/4/get/report.pdf';
    const wrapper = mountField({ modelValue: rel });
    const link = wrapper.find('a');
    expect(link.attributes('href')).toBe(new URL(rel, window.location.origin).href);
    expect(link.attributes('rel')).toBe('noopener noreferrer');
    expect(link.attributes('target')).toBe('_blank');
  });

  it('renders non-HTTP values as plain text without a link', () => {
    const wrapper = mountField({ modelValue: 'javascript:alert(1)' });
    expect(wrapper.find('a').exists()).toBe(false);
    expect(wrapper.find('span[title]').text()).toBe('javascript:alert(1)');
  });

  it('shows no link, preview or clear action for an empty value', () => {
    const fileMode = mountField({ modelValue: '' });
    expect(fileMode.find('a').exists()).toBe(false);
    expect(fileMode.findAll('button.el-button-stub')).toHaveLength(1);

    const imageMode = mountField({ modelValue: '', mode: 'image' });
    expect(imageMode.find('img').exists()).toBe(false);
  });
});
