import type { CSSProperties } from 'react';
import type { Meta, StoryObj } from '@storybook/react-vite';
import { answer, storyPending, StoryApi, type StoryRoutes } from '@/test/story-api';
import { PlaceSurface } from './PlaceSurface';

const POI_ID = 4821;
const POI_PATH = `/api/pois/${POI_ID}`;
const ARRIVAL = 'from-map' as const;

const HTTP_SERVER_ERROR = 500;
const UPSTREAM_FAILURE = { error: 'poi_detail_unavailable', detail: 'upstream HTTP 500' };

const UNRENDERED_CATEGORY = 'lighthouse';
const UNRENDERED_PLACE = {
  type: 'Feature',
  id: POI_ID,
  geometry: { type: 'Point', coordinates: [-124.0526, 46.2757] },
  properties: {
    id: POI_ID,
    name: 'Cape Disappointment Light',
    category: UNRENDERED_CATEGORY,
  },
};

const MAP_FRAME: CSSProperties = {
  position: 'relative',
  width: 390,
  height: 420,
  margin: '0 auto',
  overflow: 'hidden',
  border: '1px solid var(--rt-border)',
  borderRadius: 24,
  background: 'linear-gradient(160deg, var(--rt-fill-subtle), var(--rt-bg))',
};

const PENDING_ROUTES: StoryRoutes = { [POI_PATH]: storyPending };
const FAILED_ROUTES: StoryRoutes = { [POI_PATH]: answer(UPSTREAM_FAILURE, HTTP_SERVER_ERROR) };
const UNRENDERED_ROUTES: StoryRoutes = { [POI_PATH]: answer(UNRENDERED_PLACE) };

const meta = {
  title: 'Place/PlaceSurface',
  component: PlaceSurface,
  args: {
    poiId: POI_ID,
    arrival: ARRIVAL,
  },
  decorators: [
    (Story, { parameters }) => (
      <div style={MAP_FRAME}>
        <StoryApi routes={parameters.routes as StoryRoutes}>
          <Story />
        </StoryApi>
      </div>
    ),
  ],
  parameters: {
    layout: 'centered',
    routes: PENDING_ROUTES,
    docs: {
      description: {
        component:
          'The chrome that stands in for the Place sheet before there is a place to draw. ' +
          'PlaceSheet owns every state that has a name, a verdict or a night; this owns the ' +
          'three that have none — the detail read still in flight, the read that failed, and ' +
          'a category with no page behind it. Each one keeps the sheet’s own footprint and ' +
          'depth on the map, so the panel does not jump when the name finally arrives.',
      },
    },
  },
} satisfies Meta<typeof PlaceSurface>;

export default meta;

type Story = StoryObj<typeof meta>;

export const Loading: Story = {
  parameters: { routes: PENDING_ROUTES },
};

export const LoadFailed: Story = {
  parameters: { routes: FAILED_ROUTES },
};

export const NoDetailView: Story = {
  parameters: { routes: UNRENDERED_ROUTES },
};
